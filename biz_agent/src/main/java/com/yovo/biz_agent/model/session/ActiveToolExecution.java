package com.yovo.biz_agent.model.session;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolInvocationState;
import com.yovo.biz_agent.model.tool.ToolOrigin;

import java.util.Objects;

/**
 * 强类型在途工具执行条目（单真相源透传工具语义维度，彻底杜绝表现层对工具名做子串猜测）。
 */
public record ActiveToolExecution(
        @NonNull String callId,
        @NonNull String toolName,
        @NonNull ToolCategory category,
        @NonNull ToolExecutionClass executionClass,
        @NonNull ToolOrigin origin,
        @NonNull ToolInvocationState state,
        boolean readOnly,
        boolean asyncBackground,
        @Nullable String progressMessage,
        int retryCount,
        long startedAtMs) {

    public ActiveToolExecution {
        Objects.requireNonNull(callId, "callId");
        Objects.requireNonNull(toolName, "toolName");
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(executionClass, "executionClass");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(state, "state");
        retryCount = Math.max(0, retryCount);
    }

    @NonNull
    public ActiveToolExecution withState(@NonNull ToolInvocationState nextState, @Nullable String message) {
        return new ActiveToolExecution(
                callId, toolName, category, executionClass, origin, nextState,
                readOnly, asyncBackground, message != null ? message : progressMessage,
                retryCount, startedAtMs);
    }

    @NonNull
    public ActiveToolExecution withRetry(int nextRetryCount, @Nullable String message) {
        return new ActiveToolExecution(
                callId, toolName, category, executionClass, origin, ToolInvocationState.RETRY_BACKOFF,
                readOnly, asyncBackground, message != null ? message : progressMessage,
                Math.max(0, nextRetryCount), startedAtMs);
    }
}
