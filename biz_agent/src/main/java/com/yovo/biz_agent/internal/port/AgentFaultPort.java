package com.yovo.biz_agent.internal.port;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * 纯 Java 异常/故障上报端口（隔离 {@code biz_agent} 内核与宿主 {@code YoFaultBus}）。
 */
public interface AgentFaultPort {

    enum Severity {
        INFO,
        WARN,
        ERROR,
        FATAL
    }

    enum Domain {
        AGENT,
        AI,
        TOOL,
        MCP,
        MEMORY,
        WORKFLOW,
        REALTIME,
        MEDIA,
        SYSTEM
    }

    void report(
            @NonNull Severity severity,
            @NonNull Domain domain,
            @NonNull String code,
            @NonNull String source,
            @NonNull String message,
            boolean retryable,
            @Nullable String traceId,
            @Nullable String sessionId,
            @Nullable Throwable cause);

    default void breadcrumb(@NonNull Domain domain, @NonNull String category, @NonNull String message) {
    }

    AgentFaultPort NO_OP = (severity, domain, code, source, message, retryable, traceId, sessionId, cause) -> {
    };
}
