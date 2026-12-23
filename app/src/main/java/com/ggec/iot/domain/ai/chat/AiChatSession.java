package com.ggec.iot.domain.ai.chat;

import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.model.AiActiveModel;
import com.ggec.iot.domain.ai.model.AiChatPreferences;
import com.ggec.iot.domain.ai.model.AiConversation;
import com.ggec.iot.domain.ai.model.AiConversationSummary;
import com.ggec.iot.domain.ai.model.AiFailure;
import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.model.AiFinishReason;
import com.ggec.iot.domain.ai.model.AiGenerationDefaults;
import com.ggec.iot.domain.ai.model.AiMessage;
import com.ggec.iot.domain.ai.model.AiMessageStatus;
import com.ggec.iot.domain.ai.model.AiRole;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.voice.AiVoiceSnapshot;
import com.ggec.iot.domain.ai.policy.AiContextPolicy;
import com.ggec.iot.domain.ai.policy.AiMessageRecovery;
import com.ggec.iot.domain.ai.policy.AiTitlePolicy;
import com.ggec.iot.domain.ai.port.AiCancellable;
import com.ggec.iot.domain.ai.port.AiChatGateway;
import com.ggec.iot.domain.ai.port.AiChatListener;
import com.ggec.iot.domain.ai.port.AiChatRequest;
import com.ggec.iot.domain.ai.port.AiChatResult;
import com.ggec.iot.domain.ai.port.AiChatTurn;
import com.ggec.iot.domain.ai.port.AiClock;
import com.ggec.iot.domain.ai.port.AiConversationRepository;
import com.ggec.iot.domain.ai.port.AiIdGenerator;
import com.ggec.iot.domain.ai.port.AiSettingsRepository;
import com.ggec.iot.domain.ai.port.Subscription;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.function.UnaryOperator;

/**
 * 当前对话的状态机：收发消息、流式拼接、停止、重试、切换与删除。
 *
 * <p>所有命令都投递到同一个串行执行器上，状态只在那里修改；网关的回调线程不做保证，
 * 回调也先投回执行器再处理。每次变化发布一个不可变的 {@link AiChatState}。
 * 会话由装配根持有为应用级单例，所以生成过程不依赖界面是否存活。</p>
 */
public final class AiChatSession {

    public interface Observer {
        void onState(AiChatState state);
    }

    private final AiSettingsRepository settings;
    private final AiConversationRepository conversations;
    private final AiChatGateway gateway;
    private final AiClock clock;
    private final AiIdGenerator ids;
    private final Executor executor;
    private final AiContextPolicy contextPolicy = new AiContextPolicy();
    private final AiTitlePolicy titlePolicy = new AiTitlePolicy();
    private final AiMessageRecovery recovery = new AiMessageRecovery();
    private final CopyOnWriteArrayList<Observer> observers = new CopyOnWriteArrayList<>();

    private volatile AiChatState state;

    // 以下字段只在执行器线程上读写。
    private boolean started;
    private AiConversation conversation;
    private AiSettings snapshot = AiSettings.EMPTY;
    private boolean storageFailed;
    private int historyRevision;
    private long generation;
    private long activeToken;
    private long runStartedAt;
    @Nullable
    private AiCancellable running;

    public AiChatSession(
            AiSettingsRepository settings,
            AiConversationRepository conversations,
            AiChatGateway gateway,
            AiClock clock,
            AiIdGenerator ids,
            Executor executor) {
        this.settings = Objects.requireNonNull(settings, "settings");
        this.conversations = Objects.requireNonNull(conversations, "conversations");
        this.gateway = Objects.requireNonNull(gateway, "gateway");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.ids = Objects.requireNonNull(ids, "ids");
        this.executor = Objects.requireNonNull(executor, "executor");
        this.conversation = AiConversation.empty(ids.next(), clock.now());
        this.state = AiChatState.initial(conversation);
    }

    public AiChatState state() {
        return state;
    }

    /**
     * 订阅状态变化，订阅后会马上收到一次当前状态。回调在会话的执行器线程上，要尽快返回。
     */
    public Subscription observe(Observer observer) {
        Objects.requireNonNull(observer, "observer");
        observers.add(observer);
        executor.execute(() -> notifyOne(observer, state));
        return () -> observers.remove(observer);
    }

    /** 读取设置和最近一次对话。可重复调用，只有第一次生效。 */
    public void start() {
        executor.execute(this::ensureStarted);
    }

    public void send(String text) {
        executor.execute(() -> doSend(text));
    }

    public void stop() {
        executor.execute(this::doStop);
    }

    /** 重新生成最后一条助手回复；最后一条是用户消息时（例如上次中途被杀）直接补发。 */
    public void regenerate() {
        executor.execute(this::doRegenerate);
    }

    /**
     * 继续生成：当最后一条助手消息因达到输出上限（{@link AiFinishReason#LENGTH}）或被手动停止
     * （{@link AiMessageStatus#STOPPED}）而未完成时，无缝续写并追加到同一条回复中。
     */
    public void continueGeneration() {
        executor.execute(this::doContinueGeneration);
    }

    /**
     * 编辑指定历史用户消息并从该节点分叉重发：截断其后的旧回复并生成新回答。
     */
    public void editAndResend(String userMessageId, String newText) {
        executor.execute(() -> doEditAndResend(userMessageId, newText));
    }

    /**
     * 统一语音↔文本会话：将实时语音通话中定稿的对话轮次落盘到当前对话线程。
     */
    public void importVoiceTurns(List<AiVoiceSnapshot.Turn> turns, @Nullable String modelLabel) {
        if (turns == null || turns.isEmpty()) {
            return;
        }
        List<AiVoiceSnapshot.Turn> snapshotTurns = List.copyOf(turns);
        executor.execute(() -> doImportVoiceTurns(snapshotTurns, modelLabel));
    }

    /**
     * 读取当前对话最近的完整轮次（无锁快照），供语音通话建连后注入多轮上下文。
     */
    public List<AiChatTurn> recentVoiceContext(int maxTurns) {
        if (maxTurns <= 0) {
            return List.of();
        }
        AiChatState current = state;
        return contextPolicy.historyWindow(current.conversation().messages(), maxTurns);
    }

    public void deleteMessage(String messageId) {
        executor.execute(() -> doDeleteMessage(messageId));
    }

    public void newConversation() {
        executor.execute(() -> {
            ensureStarted();
            cancelRun();
            persist();
            conversation = AiConversation.empty(ids.next(), clock.now());
            publish();
        });
    }

    public void open(String conversationId) {
        executor.execute(() -> doOpen(conversationId));
    }

    public void deleteConversation(String conversationId) {
        executor.execute(() -> {
            ensureStarted();
            boolean current = conversation.id().equals(conversationId);
            if (current) {
                cancelRun();
            }
            guarded(() -> conversations.delete(conversationId));
            if (current) {
                conversation = AiConversation.empty(ids.next(), clock.now());
            }
            publish();
        });
    }

    public void clearAll() {
        executor.execute(() -> {
            ensureStarted();
            cancelRun();
            guarded(conversations::deleteAll);
            conversation = AiConversation.empty(ids.next(), clock.now());
            publish();
        });
    }

    public void rename(String conversationId, String title) {
        executor.execute(() -> doRename(conversationId, title));
    }

    private void ensureStarted() {
        if (started) {
            return;
        }
        started = true;
        try {
            snapshot = settings.load();
        } catch (RuntimeException unreadable) {
            storageFailed = true;
        }
        settings.observe(next -> executor.execute(() -> {
            snapshot = next;
            publish();
        }));
        List<AiConversationSummary> summaries = List.of();
        try {
            summaries = conversations.summaries();
        } catch (RuntimeException unreadable) {
            storageFailed = true;
        }
        if (!summaries.isEmpty()) {
            loadConversation(summaries.get(0).id());
        }
        publish();
    }

    private void loadConversation(String id) {
        try {
            Optional<AiConversation> found = conversations.find(id);
            if (found.isPresent()) {
                AiConversation recovered = recovery.recover(found.get());
                conversation = recovered;
                if (recovered != found.get()) {
                    persist();
                }
            }
        } catch (RuntimeException unreadable) {
            storageFailed = true;
        }
    }

    private void doSend(String raw) {
        ensureStarted();
        String text = raw == null ? "" : raw.strip();
        if (text.isEmpty() || activeToken != 0) {
            return;
        }
        snapshot = settings.load();
        Optional<AiActiveModel> active = snapshot.textModel();
        if (active.isEmpty()) {
            publish();
            return;
        }
        long now = clock.now();
        List<AiMessage> messages = new ArrayList<>(conversation.messages());
        messages.add(AiMessage.user(ids.next(), text, now));
        messages.add(AiMessage.assistantPlaceholder(ids.next(), active.get().model().id(), now));
        conversation = conversation.withMessages(messages, now);
        if (conversation.untitled()) {
            conversation = conversation.withTitle(titlePolicy.titleFor(text));
        }
        persist();
        beginRun(active.get());
    }

    private void doRegenerate() {
        ensureStarted();
        if (activeToken != 0) {
            return;
        }
        List<AiMessage> messages = new ArrayList<>(conversation.messages());
        if (!messages.isEmpty() && !messages.get(messages.size() - 1).user()) {
            messages.remove(messages.size() - 1);
        }
        if (messages.isEmpty() || !messages.get(messages.size() - 1).user()) {
            return;
        }
        snapshot = settings.load();
        Optional<AiActiveModel> active = snapshot.textModel();
        if (active.isEmpty()) {
            publish();
            return;
        }
        long now = clock.now();
        messages.add(AiMessage.assistantPlaceholder(ids.next(), active.get().model().id(), now));
        conversation = conversation.withMessages(messages, now);
        persist();
        beginRun(active.get());
    }

    private void doContinueGeneration() {
        ensureStarted();
        if (activeToken != 0) {
            return;
        }
        List<AiMessage> messages = new ArrayList<>(conversation.messages());
        if (messages.isEmpty()) {
            return;
        }
        AiMessage last = messages.get(messages.size() - 1);
        if (last.user() || (last.finishReason() != AiFinishReason.LENGTH
                && last.status() != AiMessageStatus.STOPPED)) {
            return;
        }
        snapshot = settings.load();
        Optional<AiActiveModel> active = snapshot.textModel();
        if (active.isEmpty()) {
            publish();
            return;
        }
        List<AiMessage> historyBeforeResume = List.copyOf(messages);
        long now = clock.now();
        AiMessage resuming = new AiMessage(
                last.id(), AiRole.ASSISTANT, last.text(), last.reasoning(),
                AiMessageStatus.STREAMING, null, AiFinishReason.STOP,
                last.modelLabel() != null ? last.modelLabel() : active.get().model().id(),
                last.createdAtMillis(), last.elapsedMillis(), last.usage());
        messages.set(messages.size() - 1, resuming);
        conversation = conversation.withMessages(messages, now);
        persist();
        beginContinueRun(active.get(), resuming.id(), historyBeforeResume);
    }

    private void beginContinueRun(AiActiveModel active, String messageId, List<AiMessage> historyBeforeResume) {
        AiChatPreferences preferences = snapshot.preferences();
        AiChatRequest request;
        try {
            List<AiChatTurn> baseTurns = new ArrayList<>(
                    contextPolicy.historyWindow(historyBeforeResume, AiGenerationDefaults.CONTEXT_MESSAGES));
            baseTurns.add(new AiChatTurn(AiRole.USER, "Continue from where you stopped without repeating."));
            String system = preferences.systemPrompt().isBlank() ? null : preferences.systemPrompt();
            request = new AiChatRequest(active.platform(), active.model().id(), system, baseTurns);
        } catch (IllegalStateException ignored) {
            failRun(messageId, AiFailureKind.UNKNOWN);
            return;
        }
        launchStream(request, messageId);
    }

    private void doEditAndResend(String userMessageId, String raw) {
        ensureStarted();
        if (activeToken != 0) {
            return;
        }
        String text = raw == null ? "" : raw.strip();
        if (text.isEmpty()) {
            return;
        }
        List<AiMessage> current = conversation.messages();
        int index = indexOf(current, userMessageId);
        if (index < 0 || !current.get(index).user()) {
            return;
        }
        snapshot = settings.load();
        Optional<AiActiveModel> active = snapshot.textModel();
        if (active.isEmpty()) {
            publish();
            return;
        }
        long now = clock.now();
        List<AiMessage> branched = new ArrayList<>(current.subList(0, index));
        branched.add(AiMessage.user(userMessageId, text, now));
        branched.add(AiMessage.assistantPlaceholder(ids.next(), active.get().model().id(), now));
        conversation = conversation.withMessages(branched, now);
        if (index == 0) {
            conversation = conversation.withTitle(titlePolicy.titleFor(text));
        }
        persist();
        beginRun(active.get());
    }

    private void doImportVoiceTurns(List<AiVoiceSnapshot.Turn> turns, @Nullable String modelLabel) {
        ensureStarted();
        List<AiMessage> existing = new ArrayList<>(conversation.messages());
        String firstUserText = null;
        int added = 0;
        for (AiVoiceSnapshot.Turn turn : turns) {
            String text = turn.text() == null ? "" : turn.text().strip();
            if (text.isEmpty() && turn.hasImage()) {
                text = "[图片]";
            }
            if (text.isEmpty()) {
                continue;
            }
            if (turn.user()) {
                if (firstUserText == null) {
                    firstUserText = text;
                }
                existing.add(AiMessage.user(ids.next(), text, turn.atMillis()));
            } else {
                existing.add(new AiMessage(
                        ids.next(), AiRole.ASSISTANT, text, null,
                        AiMessageStatus.COMPLETE, null, AiFinishReason.STOP,
                        modelLabel, turn.atMillis(), 0L, null));
            }
            added++;
        }
        if (added == 0) {
            return;
        }
        long now = clock.now();
        conversation = conversation.withMessages(existing, now);
        if (conversation.untitled() && firstUserText != null) {
            conversation = conversation.withTitle(titlePolicy.titleFor(firstUserText));
        }
        persist();
        publish();
    }

    private void beginRun(AiActiveModel active) {
        AiChatPreferences preferences = snapshot.preferences();
        List<AiMessage> all = conversation.messages();
        String messageId = all.get(all.size() - 1).id();
        AiChatRequest request;
        try {
            // 上下文条数不再由用户设置，统一用 APP 定的默认值。
            List<AiChatTurn> turns = contextPolicy.window(all.subList(0, all.size() - 1),
                    AiGenerationDefaults.CONTEXT_MESSAGES);
            String system = preferences.systemPrompt().isBlank() ? null : preferences.systemPrompt();
            request = new AiChatRequest(active.platform(), active.model().id(), system, turns);
        } catch (IllegalStateException ignored) {
            // 载荷只放分类：请求为什么不可用由分支本身决定，技术说明不进领域状态。
            failRun(messageId, AiFailureKind.UNKNOWN);
            return;
        }
        launchStream(request, messageId);
    }

    private void launchStream(AiChatRequest request, String messageId) {
        long token = ++generation;
        activeToken = token;
        runStartedAt = clock.now();
        AiCancellable handle;
        try {
            handle = gateway.stream(request, new AiChatListener() {
                @Override
                public void onReasoning(String delta) {
                    executor.execute(() -> onDelta(token, messageId, delta, true));
                }

                @Override
                public void onText(String delta) {
                    executor.execute(() -> onDelta(token, messageId, delta, false));
                }

                @Override
                public void onComplete(AiChatResult result) {
                    executor.execute(() -> onFinished(token, messageId, result));
                }

                @Override
                public void onFailure(AiFailure failure) {
                    executor.execute(() -> onFailed(token, messageId, failure));
                }
            });
        } catch (AiFailure failure) {
            activeToken = 0;
            failRun(messageId, failure.kind());
            return;
        } catch (RuntimeException ignored) {
            activeToken = 0;
            failRun(messageId, AiFailureKind.UNKNOWN);
            return;
        }
        if (activeToken == token) {
            running = handle;
        }
        publish();
    }

    private void failRun(String messageId, AiFailureKind kind) {
        replace(messageId, message -> message.fail(kind, 0L));
        persist();
        publish();
    }

    private void onDelta(long token, String messageId, String delta, boolean reasoning) {
        if (token != activeToken || delta.isEmpty()) {
            return;
        }
        replace(messageId, message -> reasoning ? message.appendReasoning(delta) : message.appendText(delta));
        publish();
    }

    private void onFinished(long token, String messageId, AiChatResult result) {
        if (token != activeToken) {
            return;
        }
        activeToken = 0;
        running = null;
        long elapsed = clock.now() - runStartedAt;
        replace(messageId, message -> {
            AiMessage merged = message;
            if (merged.text().isBlank() && !result.text().isBlank()) {
                merged = merged.withText(result.text());
            }
            if (merged.reasoning() == null && result.reasoning() != null) {
                merged = merged.appendReasoning(result.reasoning());
            }
            return merged.complete(result.finishReason(), result.usage(), elapsed);
        });
        touch();
        persist();
        publish();
    }

    private void onFailed(long token, String messageId, AiFailure failure) {
        if (token != activeToken) {
            return;
        }
        activeToken = 0;
        running = null;
        long elapsed = clock.now() - runStartedAt;
        replace(messageId, message -> message.fail(failure.kind(), elapsed));
        touch();
        persist();
        publish();
    }

    private void doStop() {
        if (activeToken == 0) {
            return;
        }
        cancelRun();
        persist();
        publish();
    }

    /**
     * 中断进行中的生成并收尾那条助手消息：已经收到内容的标为"已停止"，一个字都没收到的直接移除。
     */
    private void cancelRun() {
        if (activeToken == 0) {
            return;
        }
        activeToken = 0;
        AiCancellable handle = running;
        running = null;
        if (handle != null) {
            handle.cancel();
        }
        long elapsed = clock.now() - runStartedAt;
        List<AiMessage> next = new ArrayList<>();
        for (AiMessage message : conversation.messages()) {
            if (!message.streaming()) {
                next.add(message);
            } else if (!message.blank()) {
                next.add(message.stop(elapsed));
            }
        }
        conversation = conversation.withMessages(next, clock.now());
    }

    private void doDeleteMessage(String messageId) {
        ensureStarted();
        if (activeToken != 0) {
            return;
        }
        List<AiMessage> messages = new ArrayList<>(conversation.messages());
        int index = indexOf(messages, messageId);
        if (index < 0) {
            return;
        }
        boolean userMessage = messages.get(index).user();
        messages.remove(index);
        if (userMessage && index < messages.size() && !messages.get(index).user()) {
            messages.remove(index);
        }
        conversation = conversation.withMessages(messages, clock.now());
        persist();
        publish();
    }

    private void doOpen(String conversationId) {
        ensureStarted();
        if (conversation.id().equals(conversationId)) {
            return;
        }
        cancelRun();
        persist();
        loadConversation(conversationId);
        publish();
    }

    private void doRename(String conversationId, String typed) {
        ensureStarted();
        String title = titlePolicy.renamed(typed);
        if (title.isEmpty()) {
            return;
        }
        if (conversation.id().equals(conversationId)) {
            conversation = conversation.withTitle(title);
            persist();
            publish();
            return;
        }
        historyRevision++;
        try {
            Optional<AiConversation> found = conversations.find(conversationId);
            if (found.isPresent()) {
                conversations.save(found.get().withTitle(title));
            }
        } catch (RuntimeException unwritable) {
            storageFailed = true;
        }
        publish();
    }

    private void replace(String messageId, UnaryOperator<AiMessage> change) {
        for (AiMessage message : conversation.messages()) {
            if (message.id().equals(messageId)) {
                conversation = conversation.withMessageReplaced(change.apply(message));
                return;
            }
        }
    }

    private void touch() {
        conversation = conversation.withMessages(conversation.messages(), clock.now());
    }

    private static int indexOf(List<AiMessage> messages, String id) {
        for (int i = 0; i < messages.size(); i++) {
            if (messages.get(i).id().equals(id)) {
                return i;
            }
        }
        return -1;
    }

    private void persist() {
        historyRevision++;
        try {
            if (conversation.empty()) {
                conversations.delete(conversation.id());
            } else {
                conversations.save(conversation);
            }
            storageFailed = false;
        } catch (RuntimeException unwritable) {
            storageFailed = true;
        }
    }

    private void guarded(Runnable action) {
        historyRevision++;
        try {
            action.run();
        } catch (RuntimeException unwritable) {
            storageFailed = true;
        }
    }

    private void publish() {
        Optional<AiActiveModel> active = snapshot.textModel();
        AiChatState.Readiness readiness = active.isPresent()
                ? AiChatState.Readiness.READY
                : snapshot.hasConfiguredPlatform() ? AiChatState.Readiness.NO_MODEL : AiChatState.Readiness.NO_PLATFORM;
        AiChatState next = new AiChatState(started, conversation, activeToken != 0, readiness,
                active.orElse(null), snapshot.preferences(), snapshot.voiceReady(),
                storageFailed, historyRevision);
        state = next;
        for (Observer observer : observers) {
            notifyOne(observer, next);
        }
    }

    private static void notifyOne(Observer observer, AiChatState next) {
        try {
            observer.onState(next);
        } catch (RuntimeException ignored) {
            // 一个观察者出错不能拖垮会话，也不能让其他观察者收不到状态。
        }
    }
}
