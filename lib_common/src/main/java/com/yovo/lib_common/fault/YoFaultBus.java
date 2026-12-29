package com.yovo.lib_common.fault;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.fault.internal.FaultBusCore;
import com.yovo.lib_common.fault.model.FaultBreadcrumb;
import com.yovo.lib_common.fault.model.FaultDomain;
import com.yovo.lib_common.fault.model.FaultEvent;
import com.yovo.lib_common.fault.model.FaultHandling;
import com.yovo.lib_common.fault.model.FaultMetrics;
import com.yovo.lib_common.fault.model.FaultSeverity;
import com.yovo.lib_common.fault.model.FaultSubscriber;

import java.util.List;
import java.util.Map;

/**
 * 进程级统一异常总线门面。
 *
 * <p>各模块通过结构化的 {@link FaultEvent} 上报异常与降级，总线统一完成去重节流、
 * 聚合统计、面包屑留痕、写入 {@code YoLog} 以及向宿主/诊断订阅者隔离派发。</p>
 */
public final class YoFaultBus {

    private static final FaultBusCore CORE = new FaultBusCore();

    private YoFaultBus() {
    }

    public static void subscribe(@NonNull FaultSubscriber subscriber) {
        CORE.subscribe(subscriber);
    }

    public static void unsubscribe(@NonNull FaultSubscriber subscriber) {
        CORE.unsubscribe(subscriber);
    }

    @NonNull
    public static FaultEvent publish(
            @NonNull FaultSeverity severity,
            @NonNull FaultDomain domain,
            @NonNull FaultHandling handling,
            @NonNull String code,
            @NonNull String source,
            @NonNull String message,
            boolean retryable,
            @Nullable String traceId,
            @Nullable String sessionId,
            @Nullable String deviceId,
            @Nullable Map<String, String> attributes,
            @Nullable Throwable cause) {
        return CORE.publish(
                severity, domain, handling, code, source, message,
                retryable, traceId, sessionId, deviceId, attributes, cause);
    }

    @NonNull
    public static FaultEvent publish(
            @NonNull FaultSeverity severity,
            @NonNull FaultDomain domain,
            @NonNull String code,
            @NonNull String source,
            @NonNull String message,
            @Nullable Throwable cause) {
        return CORE.publish(
                severity, domain, FaultHandling.DIAGNOSTIC_ONLY, code, source, message,
                false, null, null, null, null, cause);
    }

    @NonNull
    public static FaultEvent publishUncaught(@NonNull Thread thread, @NonNull Throwable cause) {
        String threadName = thread.getName() == null ? "unknown" : thread.getName();
        String msg = "Uncaught exception on thread=" + threadName + ": " + cause.getMessage();
        return CORE.publish(
                FaultSeverity.FATAL,
                FaultDomain.SYSTEM,
                FaultHandling.FATAL_CRASH,
                "UNCAUGHT_EXCEPTION",
                threadName,
                msg,
                false,
                null,
                null,
                null,
                Map.of("threadId", String.valueOf(thread.getId())),
                cause);
    }

    public static void breadcrumb(
            @NonNull FaultDomain domain,
            @NonNull String category,
            @NonNull String message) {
        CORE.breadcrumb(domain, category, message);
    }

    @NonNull
    public static List<FaultEvent> recentFaults(int maxCount) {
        return CORE.recentFaults(maxCount);
    }

    @NonNull
    public static List<FaultBreadcrumb> recentBreadcrumbs(int maxCount) {
        return CORE.recentBreadcrumbs(maxCount);
    }

    @NonNull
    public static FaultMetrics metrics() {
        return CORE.metrics();
    }

    @NonNull
    public static String exportDiagnosticReport(int maxFaults, int maxBreadcrumbs, int maxLogs) {
        return CORE.exportDiagnosticReport(maxFaults, maxBreadcrumbs, maxLogs);
    }
}
