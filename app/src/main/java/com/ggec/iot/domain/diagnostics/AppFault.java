package com.ggec.iot.domain.diagnostics;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * 宿主纯 Java 异常/故障上报接缝（domain / ui / platform / wiring 共用，零 Android / SDK 依赖）。
 * 由装配根在建图期通过 {@link #install(Reporter)} 绑定至 {@code YoFaultBus}。
 */
public final class AppFault {

    public enum Domain {
        BLE,
        PROTOCOL,
        WIFI,
        RTSP,
        MEDIA,
        AUDIO,
        AI,
        AGENT,
        NETWORK,
        STORAGE,
        UI,
        SYSTEM
    }

    public interface Reporter {
        void report(
                @NonNull Domain domain,
                @NonNull String code,
                @NonNull String source,
                @NonNull String message,
                boolean retryable,
                @Nullable Throwable cause);

        default void breadcrumb(@NonNull Domain domain, @NonNull String category, @NonNull String message) {
        }
    }

    private static volatile Reporter reporter = (domain, code, source, message, retryable, cause) -> {
    };

    private AppFault() {
    }

    public static void install(@NonNull Reporter installed) {
        reporter = installed;
    }

    public static void report(
            @NonNull Domain domain,
            @NonNull String code,
            @NonNull String source,
            @NonNull String message,
            boolean retryable,
            @Nullable Throwable cause) {
        reporter.report(domain, code, source, message, retryable, cause);
    }

    public static void breadcrumb(@NonNull Domain domain, @NonNull String category, @NonNull String message) {
        reporter.breadcrumb(domain, category, message);
    }
}
