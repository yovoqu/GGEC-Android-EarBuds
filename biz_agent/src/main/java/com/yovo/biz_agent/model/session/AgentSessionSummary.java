package com.yovo.biz_agent.model.session;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/** 统一会话摘要（用于历史列表展示）。 */
public record AgentSessionSummary(
        @NonNull String sessionId,
        @NonNull String primaryAgentId,
        @Nullable String title,
        @Nullable String preview,
        int messageCount,
        long createdAtMs,
        long updatedAtMs,
        boolean pinned) {

    public AgentSessionSummary {
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(primaryAgentId, "primaryAgentId");
        messageCount = Math.max(0, messageCount);
    }
}
