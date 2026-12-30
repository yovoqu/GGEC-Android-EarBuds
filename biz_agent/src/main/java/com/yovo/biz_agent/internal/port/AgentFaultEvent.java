package com.yovo.biz_agent.internal.port;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * 纯 Java 结构化故障事件载荷（经由 {@link AgentEventBus} 统一汇聚至 {@link AgentFaultPort} 与链路追踪器）。
 */
public record AgentFaultEvent(
        @NonNull AgentFaultPort.Severity severity,
        @NonNull AgentFaultPort.Domain domain,
        @NonNull String code,
        @NonNull String source,
        @NonNull String message,
        boolean retryable,
        @Nullable Throwable cause) {

    public AgentFaultEvent {
        Objects.requireNonNull(severity, "severity");
        Objects.requireNonNull(domain, "domain");
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(message, "message");
    }
}
