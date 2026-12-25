package com.yovo.biz_agent.model.telemetry;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Map;
import java.util.Objects;

/** OpenTelemetry GenAI 语义规范追踪 Span。 */
public record AgentSpan(
        @NonNull String traceId,
        @NonNull String spanId,
        @Nullable String parentSpanId,
        @NonNull String name,
        long startedAtMs,
        long endedAtMs,
        @NonNull Map<String, String> attributes,
        @Nullable String errorKind) {

    public AgentSpan {
        Objects.requireNonNull(traceId, "traceId");
        Objects.requireNonNull(spanId, "spanId");
        Objects.requireNonNull(name, "name");
        attributes = Map.copyOf(Objects.requireNonNull(attributes, "attributes"));
    }

    public long durationMs() {
        return Math.max(0L, endedAtMs - startedAtMs);
    }
}
