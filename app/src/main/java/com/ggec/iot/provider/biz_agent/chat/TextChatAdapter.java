package com.ggec.iot.provider.biz_agent.chat;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.agent.AgentTextChatPort;
import com.ggec.iot.domain.ai.agent.AgentTextChatSnapshot;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.port.Subscription;
import com.ggec.iot.provider.biz_agent.catalog.AgentValueMapper;
import com.ggec.iot.provider.biz_agent.node.SessionImageRefRegistry;
import com.yovo.biz_agent.api.ConversationApi;
import com.yovo.biz_agent.api.GovernanceApi;
import com.yovo.biz_agent.model.session.AgentRuntimeSnapshot;
import com.yovo.biz_agent.model.session.AgentSessionSummary;
import com.yovo.biz_agent.model.session.ContentPart;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * 文本对话与历史薄适配器：全部文本会话统一路由至能力发现解析的主个人智能体 {@code primaryAgentId}，
 * 与实时语音、环境陪伴共享同一 Personal Agent 人格与记忆上下文，并在会话删除/清空时释放图像引用缓存。
 */
public final class TextChatAdapter implements AgentTextChatPort {

    private final ConversationApi conversations;
    private final GovernanceApi governance;
    private final String primaryAgentId;
    private final SessionImageRefRegistry imageRefRegistry;
    private final CopyOnWriteArrayList<Consumer<AgentTextChatSnapshot>> observers = new CopyOnWriteArrayList<>();
    private final AtomicInteger historyRevision = new AtomicInteger();

    private volatile AgentTextChatSnapshot latestSnapshot = AgentTextChatSnapshot.INITIAL;
    @Nullable
    private volatile String activeSessionId;

    public TextChatAdapter(
            @NonNull ConversationApi conversations,
            @NonNull GovernanceApi governance,
            @NonNull String primaryAgentId,
            @NonNull SessionImageRefRegistry imageRefRegistry) {
        this.conversations = Objects.requireNonNull(conversations, "conversations");
        this.governance = Objects.requireNonNull(governance, "governance");
        this.primaryAgentId = Objects.requireNonNull(primaryAgentId, "primaryAgentId");
        this.imageRefRegistry = Objects.requireNonNull(imageRefRegistry, "imageRefRegistry");
    }

    public void publish(@NonNull AgentRuntimeSnapshot raw, @NonNull AiSettings settings) {
        if (raw.activeTextSession() != null) {
            activeSessionId = raw.activeTextSession().sessionId();
        }
        AgentTextChatSnapshot mapped = AgentValueMapper.mapTextChatSnapshot(
                raw, settings, historyRevision.incrementAndGet());
        latestSnapshot = mapped;
        for (Consumer<AgentTextChatSnapshot> obs : observers) {
            obs.accept(mapped);
        }
    }

    public void clear() {
        observers.clear();
    }

    @Override
    public void startTextChat() {
        if (activeSessionId != null) {
            return;
        }
        List<AgentSessionSummary> existing = governance.snapshot().sessionHistory();
        if (!existing.isEmpty()) {
            activeSessionId = existing.get(0).sessionId();
            conversations.openOrLoad(activeSessionId, primaryAgentId);
        } else {
            activeSessionId = conversations.create(primaryAgentId);
        }
    }

    @Override
    public void sendTextMessage(@NonNull String text) {
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return;
        }
        if (activeSessionId == null) {
            activeSessionId = conversations.create(primaryAgentId);
        }
        conversations.sendUserMessage(activeSessionId, List.of(new ContentPart.Text(trimmed)), null);
    }

    @Override
    public void stopTextGeneration() {
        String sid = activeSessionId;
        if (sid != null) {
            conversations.stopGeneration(sid);
        }
    }

    @Override
    public void regenerateText() {
        String sid = activeSessionId;
        if (sid != null) {
            conversations.regenerateLastTurn(sid, null);
        }
    }

    @Override
    public void continueTextGeneration() {
        String sid = activeSessionId;
        if (sid != null) {
            conversations.continueGeneration(sid, null);
        }
    }

    @Override
    public void editAndResendText(@NonNull String messageId, @NonNull String newText) {
        String sid = activeSessionId;
        String trimmed = newText.trim();
        if (sid != null && !trimmed.isEmpty()) {
            conversations.editAndBranch(
                    sid, messageId, List.of(new ContentPart.Text(trimmed)), null);
        }
    }

    @Override
    public void deleteTextMessage(@NonNull String messageId) {
        String sid = activeSessionId;
        if (sid != null) {
            conversations.deleteMessage(sid, messageId);
        }
    }

    @Override
    public void newTextConversation() {
        activeSessionId = conversations.create(primaryAgentId);
    }

    @Override
    public void openTextConversation(@NonNull String conversationId) {
        activeSessionId = conversationId;
        conversations.openOrLoad(conversationId, primaryAgentId);
    }

    @Override
    public void renameTextConversation(@NonNull String conversationId, @NonNull String title) {
        conversations.rename(conversationId, title);
    }

    @Override
    public void deleteTextConversation(@NonNull String conversationId) {
        conversations.delete(conversationId);
        imageRefRegistry.clearSession(conversationId);
        if (conversationId.equals(activeSessionId)) {
            activeSessionId = conversations.create(primaryAgentId);
        }
    }

    @Override
    public void clearAllTextConversations() {
        Set<String> clearedSessionIds = new LinkedHashSet<>();
        String currentActive = activeSessionId;
        if (currentActive != null && !currentActive.isBlank()) {
            clearedSessionIds.add(currentActive);
        }
        for (AgentSessionSummary summary : governance.snapshot().sessionHistory()) {
            if (summary != null && summary.sessionId() != null && !summary.sessionId().isBlank()) {
                clearedSessionIds.add(summary.sessionId());
            }
        }
        conversations.clearAll(primaryAgentId);
        activeSessionId = null;
        for (String sessionId : clearedSessionIds) {
            imageRefRegistry.clearSession(sessionId);
        }
    }

    @Override
    public void refreshHistory() {
        conversations.refreshHistory();
    }

    @NonNull
    @Override
    public AgentTextChatSnapshot textChatSnapshot() {
        return latestSnapshot;
    }

    @NonNull
    @Override
    public Subscription observeTextChat(@NonNull Consumer<AgentTextChatSnapshot> observer) {
        Objects.requireNonNull(observer, "observer");
        observers.addIfAbsent(observer);
        observer.accept(latestSnapshot);
        return () -> observers.remove(observer);
    }
}
