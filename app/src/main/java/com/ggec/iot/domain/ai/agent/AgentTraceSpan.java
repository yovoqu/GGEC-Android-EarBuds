package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Map;
import java.util.Objects;

/**
 * Agent 运行追踪 Span 领域视图（纯 Java，供 Activity View 诊断展示）。
 */
public record AgentTraceSpan(
        @NonNull String traceId,
        @NonNull String spanId,
        @Nullable String parentSpanId,
        @NonNull String name,
        long startedAtMs,
        long endedAtMs,
        long durationMs,
        @NonNull Map<String, String> attributes,
        @Nullable String errorKind) {

    public AgentTraceSpan {
        Objects.requireNonNull(traceId, "traceId");
        Objects.requireNonNull(spanId, "spanId");
        Objects.requireNonNull(name, "name");
        attributes = Map.copyOf(Objects.requireNonNull(attributes, "attributes"));
    }
}
