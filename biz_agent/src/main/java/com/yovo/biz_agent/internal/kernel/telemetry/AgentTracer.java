package com.yovo.biz_agent.internal.kernel.telemetry;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.model.telemetry.AgentSpan;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** OpenTelemetry GenAI 语义规范追踪器（有界环形诊断缓冲，零内存泄漏）。 */
public final class AgentTracer {

    private static final String TAG = "AgentTracer";
    private static final int MAX_RETAINED_SPANS = 256;

    private final AgentClock clock;
    private final AgentLogger logger;
    private final Deque<AgentSpan> recentSpans = new ArrayDeque<>(MAX_RETAINED_SPANS);

    public AgentTracer(@NonNull AgentClock clock, @NonNull AgentLogger logger) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    @NonNull
    public String newTraceId() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    @NonNull
    public SpanHandle startSpan(
            @NonNull String traceId,
            @Nullable String parentSpanId,
            @NonNull String name,
            @NonNull Map<String, String> attributes) {
        return new SpanHandle(
                traceId,
                UUID.randomUUID().toString().substring(0, 16),
                parentSpanId,
                name,
                clock.nowMs(),
                attributes);
    }

    @NonNull
    public List<AgentSpan> recentSpans() {
        synchronized (recentSpans) {
            return List.copyOf(new ArrayList<>(recentSpans));
        }
    }

    private void record(@NonNull AgentSpan span) {
        synchronized (recentSpans) {
            if (recentSpans.size() >= MAX_RETAINED_SPANS) {
                recentSpans.pollFirst();
            }
            recentSpans.addLast(span);
        }
        logger.d(TAG, "span=" + span.name()
                + " trace=" + span.traceId().substring(0, Math.min(8, span.traceId().length()))
                + " durMs=" + span.durationMs()
                + (span.errorKind() != null ? " err=" + span.errorKind() : ""));
    }

    public final class SpanHandle {
        private final String traceId;
        private final String spanId;
        @Nullable
        private final String parentSpanId;
        private final String name;
        private final long startedAtMs;
        private final Map<String, String> attributes;
        private boolean ended;

        private SpanHandle(
                String traceId,
                String spanId,
                @Nullable String parentSpanId,
                String name,
                long startedAtMs,
                Map<String, String> attributes) {
            this.traceId = traceId;
            this.spanId = spanId;
            this.parentSpanId = parentSpanId;
            this.name = name;
            this.startedAtMs = startedAtMs;
            this.attributes = Map.copyOf(attributes);
        }

        @NonNull
        public String spanId() {
            return spanId;
        }

        public void endOk() {
            end(null);
        }

        public void endError(@NonNull String errorKind) {
            end(Objects.requireNonNull(errorKind, "errorKind"));
        }

        private void end(@Nullable String errorKind) {
            if (ended) {
                return;
            }
            ended = true;
            record(new AgentSpan(
                    traceId, spanId, parentSpanId, name,
                    startedAtMs, clock.nowMs(), attributes, errorKind));
        }
    }
}
