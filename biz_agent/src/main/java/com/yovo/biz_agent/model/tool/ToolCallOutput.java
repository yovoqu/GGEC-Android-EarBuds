package com.yovo.biz_agent.model.tool;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * 单次工具调用完成后的标准化治理输出（包含终态、业务结果、序列化 JSON、卸载产物 URI 与重试统计）。
 */
public record ToolCallOutput(
        @NonNull String callId,
        @NonNull String toolName,
        @NonNull ToolInvocationState state,
        @NonNull ToolOutcome outcome,
        @NonNull String outputJson,
        @Nullable String artifactUri,
        long durationMs,
        int retryCount) {

    public ToolCallOutput {
        Objects.requireNonNull(callId, "callId");
        Objects.requireNonNull(toolName, "toolName");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(outcome, "outcome");
        Objects.requireNonNull(outputJson, "outputJson");
        durationMs = Math.max(0L, durationMs);
        retryCount = Math.max(0, retryCount);
    }
}
