package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.session.ContentPart;

import java.util.List;

/**
 * 文本/多模态多轮会话与历史管理控制面（含完整单条消息删除、编辑分叉、续写与清空）。
 */
public interface ConversationApi {

    @NonNull
    String create(@NonNull String agentId);

    void openOrLoad(@NonNull String sessionId, @NonNull String defaultAgentId);

    void sendUserMessage(@NonNull String sessionId, @NonNull List<ContentPart> parts, @Nullable ModelRef modelOverride);

    void stopGeneration(@NonNull String sessionId);

    void regenerateLastTurn(@NonNull String sessionId, @Nullable ModelRef modelOverride);

    void continueGeneration(@NonNull String sessionId, @Nullable ModelRef modelOverride);

    void editAndBranch(@NonNull String sessionId, @NonNull String userMessageId,
                       @NonNull List<ContentPart> newParts, @Nullable ModelRef modelOverride);

    void deleteMessage(@NonNull String sessionId, @NonNull String messageId);

    void rename(@NonNull String sessionId, @NonNull String newTitle);

    void delete(@NonNull String sessionId);

    void clearAll(@NonNull String defaultAgentId);

    void refreshHistory();
}
