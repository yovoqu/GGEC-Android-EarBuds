package com.yovo.biz_ggec_wy.provider.lib_common.log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.fault.YoFaultBus;
import com.yovo.lib_common.fault.model.FaultDomain;
import com.yovo.lib_common.fault.model.FaultHandling;
import com.yovo.lib_common.fault.model.FaultSeverity;
import com.yovo.lib_common.log.YoLog;
import com.yovo.lib_common.log.YoLogBootstrap;

/**
 * WY 模块唯一日志门面，同时是 {@code lib_common.log} 的 Provider 接入点。
 *
 * <p>本类只做一行转发：日志级别、落盘、滚动与降级全部由 {@code lib_common.log} 决定，
 * 模块内不复制任何日志实现。</p>
 *
 * <p>初始化不是本类的职责：宿主必须在使用 SDK 前调用 {@code YoLogBootstrap.initOnce(...)}，
 * 这里只做断言，不做默认配置兜底（兜底会把宿主配置改写成 logcat-only）。</p>
 */
public final class WyLog {

    private WyLog() {
    }

    /**
     * 断言宿主已完成日志初始化。
     *
     * @throws IllegalStateException 日志尚未初始化
     */
    public static void requireInitialized() {
        YoLogBootstrap.requireInitialized();
    }

    public static void d(@NonNull String tag, @NonNull String message) {
        YoLog.d(tag, message);
    }

    public static void d(@NonNull String tag, @NonNull String message,
                         @Nullable Throwable throwable) {
        YoLog.d(tag, message, throwable);
    }

    public static void i(@NonNull String tag, @NonNull String message) {
        YoLog.i(tag, message);
    }

    public static void i(@NonNull String tag, @NonNull String message,
                         @Nullable Throwable throwable) {
        YoLog.i(tag, message, throwable);
    }

    public static void w(@NonNull String tag, @NonNull String message) {
        YoLog.w(tag, message);
    }

    public static void w(@NonNull String tag, @NonNull String message,
                         @Nullable Throwable throwable) {
        YoLog.w(tag, message, throwable);
    }

    public static void e(@NonNull String tag, @NonNull String message) {
        YoLog.e(tag, message);
    }

    public static void e(@NonNull String tag, @NonNull String message,
                         @Nullable Throwable throwable) {
        YoFaultBus.publish(
                FaultSeverity.ERROR,
                FaultDomain.BLE,
                FaultHandling.DIAGNOSTIC_ONLY,
                "WY_ERROR",
                tag,
                message,
                false,
                null,
                null,
                null,
                null,
                throwable);
    }

    public static void stateTransition(@NonNull String tag, @NonNull String entity,
                                       @NonNull String from, @NonNull String to,
                                       @Nullable String reason) {
        YoLog.stateTransition(tag, entity, from, to, reason);
        YoFaultBus.breadcrumb(FaultDomain.BLE, entity, from + " -> " + to + (reason != null ? " (" + reason + ")" : ""));
    }
}
