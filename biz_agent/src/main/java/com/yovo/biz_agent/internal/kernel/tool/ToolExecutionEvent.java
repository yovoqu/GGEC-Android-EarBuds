package com.yovo.biz_agent.internal.kernel.tool;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.tool.ToolInvocationState;

import java.util.Objects;

/**
 * 发布至 {@code AgentEventBus}（{@code TopicId.TOOL}）的结构化工具执行与审批生命周期事件。
 */
public record ToolExecutionEvent(
        @NonNull String callId,
        @NonNull String toolName,
        @NonNull ToolInvocationState state,
        @Nullable String ticketId,
        @Nullable String artifactUri,
        @Nullable String detail,
        long durationMs,
        int retryCount) {

    public ToolExecutionEvent {
        Objects.requireNonNull(callId, "callId");
        Objects.requireNonNull(toolName, "toolName");
        Objects.requireNonNull(state, "state");
        durationMs = Math.max(0L, durationMs);
        retryCount = Math.max(0, retryCount);
    }
}
