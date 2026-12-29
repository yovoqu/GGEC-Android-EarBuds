package com.yovo.biz_agent.internal.android.log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentFaultPort;
import com.yovo.lib_common.fault.YoFaultBus;
import com.yovo.lib_common.fault.model.FaultDomain;
import com.yovo.lib_common.fault.model.FaultHandling;
import com.yovo.lib_common.fault.model.FaultSeverity;

/**
 * {@link AgentFaultPort} 的 Android 宿主适配器：统一桥接到 {@code lib_common} 的 {@link YoFaultBus}。
 */
public final class AgentFaultAdapter implements AgentFaultPort {

    public static final AgentFaultAdapter INSTANCE = new AgentFaultAdapter();

    private AgentFaultAdapter() {
    }

    @Override
    public void report(
            @NonNull Severity severity,
            @NonNull Domain domain,
            @NonNull String code,
            @NonNull String source,
            @NonNull String message,
            boolean retryable,
            @Nullable String traceId,
            @Nullable String sessionId,
            @Nullable Throwable cause) {
        YoFaultBus.publish(
                mapSeverity(severity),
                mapDomain(domain),
                severity == Severity.FATAL ? FaultHandling.FATAL_CRASH : FaultHandling.DIAGNOSTIC_ONLY,
                code,
                "YoAgent/" + source,
                message,
                retryable,
                traceId,
                sessionId,
                null,
                null,
                cause);
    }

    @Override
    public void breadcrumb(@NonNull Domain domain, @NonNull String category, @NonNull String message) {
        YoFaultBus.breadcrumb(mapDomain(domain), "YoAgent/" + category, message);
    }

    @NonNull
    private static FaultSeverity mapSeverity(@NonNull Severity severity) {
        return switch (severity) {
            case INFO -> FaultSeverity.INFO;
            case WARN -> FaultSeverity.WARN;
            case ERROR -> FaultSeverity.ERROR;
            case FATAL -> FaultSeverity.FATAL;
        };
    }

    @NonNull
    private static FaultDomain mapDomain(@NonNull Domain domain) {
        return switch (domain) {
            case AI -> FaultDomain.AI;
            case MEDIA -> FaultDomain.MEDIA;
            case SYSTEM -> FaultDomain.SYSTEM;
            case AGENT, TOOL, MCP, MEMORY, WORKFLOW, REALTIME -> FaultDomain.AGENT;
        };
    }
}
