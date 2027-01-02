package com.ggec.iot.provider.lib_common.log;

import android.content.Context;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.diagnostics.AppFault;
import com.ggec.iot.domain.diagnostics.AppLog;
import com.yovo.lib_common.fault.YoFaultBus;
import com.yovo.lib_common.fault.model.FaultDomain;
import com.yovo.lib_common.fault.model.FaultHandling;
import com.yovo.lib_common.fault.model.FaultSeverity;
import com.yovo.lib_common.log.YoLog;
import com.yovo.lib_common.log.YoLogBootstrap;
import com.yovo.lib_common.log.model.FileNamePolicy;
import com.yovo.lib_common.log.model.LogConfig;
import com.yovo.lib_common.log.model.LogLevel;
import com.yovo.lib_common.system.file.model.PathTarget;

import java.util.Map;

/**
 * App 侧 YoLog / YoFaultBus 配置与宿主纯 Java 接缝（{@link AppLog} / {@link AppFault}）的唯一落点。
 */
public final class YoLogProvider {

    private YoLogProvider() {
    }

    /** 用 App 的日志配置做一次幂等初始化，并安装全局 AppLog / AppFault 接缝。 */
    public static void bootstrap(@NonNull Context context) {
        bootstrap(context, false);
    }

    /** 用 App 的日志配置做一次幂等初始化，按构建变体策略控制是否启用 DEBUG 级别诊断日志。 */
    public static void bootstrap(@NonNull Context context, boolean verboseDiagnosticsEnabled) {
        YoLogBootstrap.initOnce(context.getApplicationContext(), config(verboseDiagnosticsEnabled));
        installSeams();
    }

    private static void installSeams() {
        AppLog.install(new AppLog.Sink() {
            @Override
            public void log(@NonNull AppLog.Level level, @NonNull String tag,
                            @NonNull String message, @Nullable Throwable error) {
                switch (level) {
                    case DEBUG -> YoLog.d(tag, message, error);
                    case INFO -> YoLog.i(tag, message, error);
                    case WARN -> YoLog.w(tag, message, error);
                    case ERROR -> YoLog.e(tag, message, error);
                }
            }

            @Override
            public void stateTransition(@NonNull String tag, @NonNull String entity,
                                        @NonNull String fromState, @NonNull String toState,
                                        @Nullable String reason) {
                YoLog.stateTransition(tag, entity, fromState, toState, reason);
            }

            @Override
            public void event(@NonNull AppLog.Level level, @NonNull String tag,
                              @NonNull String eventCode, @NonNull String message,
                              @Nullable Map<String, String> fields, @Nullable Throwable error) {
                YoLog.event(toLogLevel(level), tag, eventCode, message, fields, error);
            }
        });
        AppFault.install(new AppFault.Reporter() {
            @Override
            public void report(@NonNull AppFault.Domain domain, @NonNull String code,
                               @NonNull String source, @NonNull String message,
                               boolean retryable, @Nullable Throwable cause) {
                YoFaultBus.publish(
                        FaultSeverity.ERROR,
                        toFaultDomain(domain),
                        FaultHandling.DIAGNOSTIC_ONLY,
                        code,
                        source,
                        message,
                        retryable,
                        null,
                        null,
                        null,
                        null,
                        cause);
            }

            @Override
            public void breadcrumb(@NonNull AppFault.Domain domain, @NonNull String category,
                                   @NonNull String message) {
                YoFaultBus.breadcrumb(toFaultDomain(domain), category, message);
            }
        });
    }

    @NonNull
    public static String exportDiagnosticReport(int maxFaults, int maxBreadcrumbs, int maxLogs) {
        return YoFaultBus.exportDiagnosticReport(maxFaults, maxBreadcrumbs, maxLogs);
    }

    @NonNull
    private static LogConfig config(boolean verboseDiagnosticsEnabled) {
        return LogConfig.builder()
                .defaultTag("Earbuds")
                .minLevel(verboseDiagnosticsEnabled ? LogLevel.DEBUG : LogLevel.INFO)
                .enableLogcat(true)
                .enableFile(true)
                .fileTarget(PathTarget.externalFiles("YoSdkLog"))
                .fallbackFileTarget(PathTarget.internalFiles("YoSdkLog"))
                .fileNamePolicy(FileNamePolicy.fixed("earbuds.log"))
                .ringBufferCapacity(1024)
                .rateLimit(2000, 10)
                .redactPii(true)
                .installCrashFlush(true)
                .build();
    }

    @NonNull
    private static LogLevel toLogLevel(@NonNull AppLog.Level level) {
        return switch (level) {
            case DEBUG -> LogLevel.DEBUG;
            case INFO -> LogLevel.INFO;
            case WARN -> LogLevel.WARN;
            case ERROR -> LogLevel.ERROR;
        };
    }

    @NonNull
    private static FaultDomain toFaultDomain(@NonNull AppFault.Domain domain) {
        return switch (domain) {
            case BLE -> FaultDomain.BLE;
            case PROTOCOL -> FaultDomain.PROTOCOL;
            case WIFI -> FaultDomain.WIFI;
            case RTSP -> FaultDomain.RTSP;
            case MEDIA -> FaultDomain.MEDIA;
            case AUDIO -> FaultDomain.AUDIO;
            case AI -> FaultDomain.AI;
            case AGENT -> FaultDomain.AGENT;
            case NETWORK -> FaultDomain.NETWORK;
            case STORAGE -> FaultDomain.STORAGE;
            case UI -> FaultDomain.UI;
            case SYSTEM -> FaultDomain.SYSTEM;
        };
    }
}
