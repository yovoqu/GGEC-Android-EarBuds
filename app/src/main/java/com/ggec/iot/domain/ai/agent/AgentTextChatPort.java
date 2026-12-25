package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.port.Subscription;

import java.util.function.Consumer;

/**
 * 文本对话与会话历史专用领域端口（ISP 窄端口：仅对 AiChatViewModel / AiHistoryViewModel 可见）。
 */
public interface AgentTextChatPort {

    void startTextChat();

    void sendTextMessage(@NonNull String text);

    void stopTextGeneration();

    void regenerateText();

    void continueTextGeneration();

    void editAndResendText(@NonNull String messageId, @NonNull String newText);

    void deleteTextMessage(@NonNull String messageId);

    void newTextConversation();

    void openTextConversation(@NonNull String conversationId);

    void renameTextConversation(@NonNull String conversationId, @NonNull String title);

    void deleteTextConversation(@NonNull String conversationId);

    void clearAllTextConversations();

    void refreshHistory();

    @NonNull
    AgentTextChatSnapshot textChatSnapshot();

    @NonNull
    Subscription observeTextChat(@NonNull Consumer<AgentTextChatSnapshot> observer);
}
