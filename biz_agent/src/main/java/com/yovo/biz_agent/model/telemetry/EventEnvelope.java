package com.yovo.biz_agent.model.telemetry;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/** 不可变事件信封（带 traceId 供 OTel 链路追踪）。 */
public record EventEnvelope<T>(
        @NonNull String eventId,
        @NonNull String traceId,
        @NonNull TopicId topic,
        @Nullable String sessionId,
        @Nullable String sourceAgentId,
        long timestampMs,
        @NonNull T payload) {

    public EventEnvelope {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(traceId, "traceId");
        Objects.requireNonNull(topic, "topic");
        Objects.requireNonNull(payload, "payload");
    }
}
