package com.ggec.iot.provider.biz_agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.agent.AgentTextChatPort;
import com.ggec.iot.domain.ai.agent.AgentTextChatSnapshot;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.port.Subscription;
import com.yovo.biz_agent.agents.chat.GeneralChatPlugin;
import com.yovo.biz_agent.api.ConversationApi;
import com.yovo.biz_agent.api.GovernanceApi;
import com.yovo.biz_agent.model.session.AgentRuntimeSnapshot;
import com.yovo.biz_agent.model.session.AgentSessionSummary;
import com.yovo.biz_agent.model.session.ContentPart;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

/**
 * 包私有文本对话与历史协作者：实现 {@link AgentTextChatPort}，含完整单条消息删除与清空。
 */
final class TextChatBridge implements AgentTextChatPort {

    private final ConversationApi conversations;
    private final GovernanceApi governance;
    private final CopyOnWriteArrayList<Consumer<AgentTextChatSnapshot>> observers = new CopyOnWriteArrayList<>();
    private final AtomicInteger historyRevision = new AtomicInteger();

    private volatile AgentTextChatSnapshot latestSnapshot = AgentTextChatSnapshot.INITIAL;
    @Nullable
    private volatile String activeSessionId;

    TextChatBridge(@NonNull ConversationApi conversations, @NonNull GovernanceApi governance) {
        this.conversations = Objects.requireNonNull(conversations, "conversations");
        this.governance = Objects.requireNonNull(governance, "governance");
    }

    void publish(@NonNull AgentRuntimeSnapshot raw, @NonNull AiSettings settings) {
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

    void clear() {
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
            conversations.openOrLoad(activeSessionId, GeneralChatPlugin.AGENT_ID);
        } else {
            activeSessionId = conversations.create(GeneralChatPlugin.AGENT_ID);
        }
    }

    @Override
    public void sendTextMessage(@NonNull String text) {
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return;
        }
        if (activeSessionId == null) {
            activeSessionId = conversations.create(GeneralChatPlugin.AGENT_ID);
        }
        conversations.sendUserMessage(activeSessionId, List.of(new ContentPart.Text(trimmed)), null);
    }

    @Override
    public void stopTextGeneration() {
        if (activeSessionId != null) {
            conversations.stopGeneration(activeSessionId);
        }
    }

    @Override
    public void regenerateText() {
        if (activeSessionId != null) {
            conversations.regenerateLastTurn(activeSessionId, null);
        }
    }

    @Override
    public void continueTextGeneration() {
        if (activeSessionId != null) {
            conversations.continueGeneration(activeSessionId, null);
        }
    }

    @Override
    public void editAndResendText(@NonNull String messageId, @NonNull String newText) {
        if (activeSessionId != null && !newText.trim().isEmpty()) {
            conversations.editAndBranch(
                    activeSessionId, messageId, List.of(new ContentPart.Text(newText.trim())), null);
        }
    }

    @Override
    public void deleteTextMessage(@NonNull String messageId) {
        if (activeSessionId != null) {
            conversations.deleteMessage(activeSessionId, messageId);
        }
    }

    @Override
    public void newTextConversation() {
        activeSessionId = conversations.create(GeneralChatPlugin.AGENT_ID);
    }

    @Override
    public void openTextConversation(@NonNull String conversationId) {
        activeSessionId = conversationId;
        conversations.openOrLoad(conversationId, GeneralChatPlugin.AGENT_ID);
    }

    @Override
    public void renameTextConversation(@NonNull String conversationId, @NonNull String title) {
        conversations.rename(conversationId, title);
    }

    @Override
    public void deleteTextConversation(@NonNull String conversationId) {
        conversations.delete(conversationId);
        if (conversationId.equals(activeSessionId)) {
            activeSessionId = conversations.create(GeneralChatPlugin.AGENT_ID);
        }
    }

    @Override
    public void clearAllTextConversations() {
        conversations.clearAll(GeneralChatPlugin.AGENT_ID);
        activeSessionId = null;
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
