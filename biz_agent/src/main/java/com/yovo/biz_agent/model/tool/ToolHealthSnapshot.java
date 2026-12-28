package com.yovo.biz_agent.model.tool;

import androidx.annotation.NonNull;

import java.util.Objects;

/**
 * 单工具熔断与健康度诊断快照。
 */
public record ToolHealthSnapshot(
        @NonNull String toolName,
        @NonNull ToolCircuitState circuitState,
        int consecutiveFailures,
        long openUntilMs,
        long totalCalls,
        long totalFailures) {

    public ToolHealthSnapshot {
        Objects.requireNonNull(toolName, "toolName");
        Objects.requireNonNull(circuitState, "circuitState");
        consecutiveFailures = Math.max(0, consecutiveFailures);
        openUntilMs = Math.max(0L, openUntilMs);
        totalCalls = Math.max(0L, totalCalls);
        totalFailures = Math.max(0L, totalFailures);
    }
}
