package com.yovo.biz_agent.model.context;

import androidx.annotation.NonNull;

import java.util.Objects;

/** 上下文装配预算与压力诊断报告。 */
public record ContextBudgetReport(
        int modelContextWindowTokens,
        int targetBudgetTokens,
        int estimatedSystemTokens,
        int estimatedHistoryTokens,
        int estimatedTotalTokens,
        int clearedToolResultsCount,
        boolean compactedThisTurn,
        boolean usedLlmCompactor,
        boolean emergencyTrimmed,
        @NonNull PressureZone pressureZone) {

    public enum PressureZone {
        HEALTHY_GREEN,
        CLEARED_YELLOW,
        COMPACTED_ORANGE,
        EMERGENCY_RED
    }

    public ContextBudgetReport {
        Objects.requireNonNull(pressureZone, "pressureZone");
    }
}
