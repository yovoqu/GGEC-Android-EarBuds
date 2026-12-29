package com.yovo.biz_agent.model.run;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * Agent Run 暂停/恢复持久化检查点（纯 Java 21 不可变值对象）。
 */
public record RunCheckpoint(
        @NonNull String runId,
        @NonNull String sessionId,
        @NonNull String activeAgentId,
        @NonNull AgentRunState state,
        int stepCount,
        int toolCallsUsed,
        int handoffCount,
        @Nullable String pausedReason,
        @Nullable String dynamicContextNote,
        long updatedAtMs) {

    public RunCheckpoint {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(activeAgentId, "activeAgentId");
        Objects.requireNonNull(state, "state");
        if (runId.isBlank()) {
            throw new IllegalArgumentException("runId must not be blank");
        }
        if (sessionId.isBlank()) {
            throw new IllegalArgumentException("sessionId must not be blank");
        }
        if (activeAgentId.isBlank()) {
            throw new IllegalArgumentException("activeAgentId must not be blank");
        }
        stepCount = Math.max(0, stepCount);
        toolCallsUsed = Math.max(0, toolCallsUsed);
        handoffCount = Math.max(0, handoffCount);
    }
}
