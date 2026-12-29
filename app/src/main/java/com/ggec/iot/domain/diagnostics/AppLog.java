package com.ggec.iot.domain.diagnostics;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Map;

/**
 * 宿主纯 Java 日志接缝（domain / ui / platform / wiring 共用，零 Android / SDK 依赖）。
 * 由装配根在建图期通过 {@link #install(Sink)} 绑定至 {@code YoLog}。
 */
public final class AppLog {

    public enum Level {
        DEBUG,
        INFO,
        WARN,
        ERROR
    }

    public interface Sink {
        void log(@NonNull Level level, @NonNull String tag, @NonNull String message, @Nullable Throwable error);

        default void stateTransition(
                @NonNull String tag,
                @NonNull String entity,
                @NonNull String fromState,
                @NonNull String toState,
                @Nullable String reason) {
            String msg = entity + " " + fromState + " -> " + toState
                    + (reason != null && !reason.isEmpty() ? " (" + reason + ")" : "");
            log(Level.INFO, tag, msg, null);
        }

        default void event(
                @NonNull Level level,
                @NonNull String tag,
                @NonNull String eventCode,
                @NonNull String message,
                @Nullable Map<String, String> fields,
                @Nullable Throwable error) {
            log(level, tag, "[" + eventCode + "] " + message, error);
        }
    }

    private static volatile Sink sink = (level, tag, message, error) -> {
    };

    private AppLog() {
    }

    public static void install(@NonNull Sink installed) {
        sink = installed;
    }

    public static void d(@NonNull String tag, @NonNull String message) {
        sink.log(Level.DEBUG, tag, message, null);
    }

    public static void i(@NonNull String tag, @NonNull String message) {
        sink.log(Level.INFO, tag, message, null);
    }

    public static void w(@NonNull String tag, @NonNull String message) {
        sink.log(Level.WARN, tag, message, null);
    }

    public static void w(@NonNull String tag, @NonNull String message, @Nullable Throwable error) {
        sink.log(Level.WARN, tag, message, error);
    }

    public static void e(@NonNull String tag, @NonNull String message) {
        sink.log(Level.ERROR, tag, message, null);
    }

    public static void e(@NonNull String tag, @NonNull String message, @Nullable Throwable error) {
        sink.log(Level.ERROR, tag, message, error);
    }

    public static void stateTransition(
            @NonNull String tag,
            @NonNull String entity,
            @NonNull String fromState,
            @NonNull String toState,
            @Nullable String reason) {
        sink.stateTransition(tag, entity, fromState, toState, reason);
    }

    public static void event(
            @NonNull Level level,
            @NonNull String tag,
            @NonNull String eventCode,
            @NonNull String message,
            @Nullable Map<String, String> fields,
            @Nullable Throwable error) {
        sink.event(level, tag, eventCode, message, fields, error);
    }
}
