package com.yovo.biz_agent.model.run;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;

import java.util.Objects;

/**
 * 单次 Agent Run 终态汇总结果（包含最终主控 Agent、助手回复、累计用量、步数/工具/交接统计与错误载荷）。
 */
public record RunResult(
        @NonNull String runId,
        @NonNull String sessionId,
        @NonNull String finalAgentId,
        @NonNull AgentRunState finalState,
        @Nullable AgentMessage finalAssistantMessage,
        @NonNull AgentUsage totalUsage,
        int reasoningSteps,
        int toolCallCount,
        int handoffCount,
        @Nullable AgentError error,
        long durationMs) {

    public RunResult {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(sessionId, "sessionId");
        Objects.requireNonNull(finalAgentId, "finalAgentId");
        Objects.requireNonNull(finalState, "finalState");
        if (!finalState.isTerminal()) {
            throw new IllegalArgumentException("RunResult.finalState must be terminal: " + finalState);
        }
        totalUsage = totalUsage == null ? AgentUsage.EMPTY : totalUsage;
        reasoningSteps = Math.max(0, reasoningSteps);
        toolCallCount = Math.max(0, toolCallCount);
        handoffCount = Math.max(0, handoffCount);
        durationMs = Math.max(0L, durationMs);
    }

    public boolean isSuccess() {
        return finalState == AgentRunState.COMPLETED;
    }
}
