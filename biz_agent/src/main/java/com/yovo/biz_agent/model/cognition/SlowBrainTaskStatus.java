package com.yovo.biz_agent.model.cognition;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Locale;

/**
 * System 2（慢脑深思 / 异步后台工具 / 工作流任务）的强类型生命周期状态枚举。
 */
public enum SlowBrainTaskStatus {
    QUEUED,
    RETRIEVING_MEMORY,
    REASONING,
    EXECUTING_TOOL,
    AWAITING_APPROVAL,
    SYNTHESIZING,
    AWAITING_DELIVERY,
    DELIVERED,
    COMPLETED,
    FAILED,
    CANCELLED;

    /** 是否仍处于进行中（尚未到达终态）。 */
    public boolean isActive() {
        return switch (this) {
            case QUEUED, RETRIEVING_MEMORY, REASONING, EXECUTING_TOOL,
                    AWAITING_APPROVAL, SYNTHESIZING, AWAITING_DELIVERY -> true;
            case DELIVERED, COMPLETED, FAILED, CANCELLED -> false;
        };
    }

    /** 是否已到达终态。 */
    public boolean isTerminal() {
        return !isActive();
    }

    /** 安全解析持久化字符串，兼容历史运行状态值。 */
    @NonNull
    public static SlowBrainTaskStatus fromWireValue(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return QUEUED;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        if ("RUNNING".equals(normalized) || "THINKING_S2".equals(normalized)) {
            return REASONING;
        }
        if ("INSIGHT_READY".equals(normalized)) {
            return AWAITING_DELIVERY;
        }
        try {
            return SlowBrainTaskStatus.valueOf(normalized);
        } catch (IllegalArgumentException ex) {
            return QUEUED;
        }
    }
}
