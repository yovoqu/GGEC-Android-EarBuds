package com.yovo.biz_agent.model.background;

import androidx.annotation.NonNull;

import java.util.Objects;

/**
 * OpenClaw / Letta 风格的后台 Heartbeat / Routine 例程规格。
 */
public record RoutineSpec(
        @NonNull String routineId,
        @NonNull String agentId,
        @NonNull String name,
        long intervalMs,
        @NonNull String payloadJson,
        int urgency,
        boolean enabled) {

    public RoutineSpec {
        Objects.requireNonNull(routineId, "routineId");
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(payloadJson, "payloadJson");
        if (intervalMs < 5_000L) {
            throw new IllegalArgumentException("Routine intervalMs must be >= 5000ms");
        }
    }
}
