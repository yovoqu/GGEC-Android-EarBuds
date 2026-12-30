package com.yovo.lib_ai.internal.common.diagnostics;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ai.internal.security.YoRedactor;
import com.yovo.lib_common.log.YoLog;
import com.yovo.lib_common.log.YoLogBootstrap;

/**
 * lib_ai 唯一日志门面。
 *
 * <p>模块内所有日志点统一调用本类；本类直接委托 {@code lib_common} 的 {@link YoLog}
 * （Logcat + 文件落盘：异步、滚动、保留、降级），不设中间端口/适配类。
 * 本类是 lib_ai 中唯一允许直接依赖 {@code com.yovo.lib_common.log} 的类，
 * 作为 lib_ai 与 lib_common 之间的日志对接缝（Provider seam）。</p>
 */
public final class YoAiLogger {

    /** 模块级降噪开关：false 时本模块全部日志静默（仍需全局 YoLog 级别过滤）。 */
    private static volatile boolean enabled = true;

    private YoAiLogger() {
    }

    public static void setEnabled(boolean value) {
        enabled = value;
    }

    public static boolean isEnabled() {
        return enabled;
    }

    /**
     * 宿主必须先用真实配置初始化 YoLog；本方法只做「未初始化即失败」的前置断言，
     * 不再用安全默认配置兜底（兜底会永久占用真实配置）。
     */
    public static void requireInitialized() {
        YoLogBootstrap.requireInitialized();
    }

    public static void v(@NonNull String tag, @NonNull String message) {
        if (enabled) {
            YoLog.v(tag, YoRedactor.redact(message));
        }
    }

    public static void d(@NonNull String tag, @NonNull String message) {
        if (enabled) {
            YoLog.d(tag, YoRedactor.redact(message));
        }
    }

    public static void d(@NonNull String tag, @NonNull String message,
                         @Nullable Throwable throwable) {
        if (enabled) {
            YoLog.d(tag, YoRedactor.redact(message), throwable);
        }
    }

    public static void i(@NonNull String tag, @NonNull String message) {
        if (enabled) {
            YoLog.i(tag, YoRedactor.redact(message));
        }
    }

    public static void i(@NonNull String tag, @NonNull String message,
                         @Nullable Throwable throwable) {
        if (enabled) {
            YoLog.i(tag, YoRedactor.redact(message), throwable);
        }
    }

    public static void w(@NonNull String tag, @NonNull String message) {
        if (enabled) {
            YoLog.w(tag, YoRedactor.redact(message));
        }
    }

    public static void w(@NonNull String tag, @NonNull String message,
                         @Nullable Throwable throwable) {
        if (enabled) {
            YoLog.w(tag, YoRedactor.redact(message), throwable);
        }
    }

    public static void e(@NonNull String tag, @NonNull String message) {
        if (enabled) {
            YoLog.e(tag, YoRedactor.redact(message));
        }
    }

    public static void e(@NonNull String tag, @NonNull String message,
                         @Nullable Throwable throwable) {
        if (enabled) {
            YoLog.e(tag, YoRedactor.redact(message), throwable);
        }
    }

    // ── 上下文（类 MDC）────────────────────────────────────────

    public static void putContext(@NonNull String key, @NonNull String value) {
        YoLog.putContext(key, YoRedactor.redact(value));
    }

    public static void removeContext(@NonNull String key) {
        YoLog.removeContext(key);
    }

    public static void clearContext() {
        YoLog.clearContext();
    }
}
