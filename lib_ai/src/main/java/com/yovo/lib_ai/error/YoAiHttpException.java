package com.yovo.lib_ai.error;

import androidx.annotation.Nullable;

import java.time.ZonedDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.util.Locale;

/**
 * 服务端返回了非成功 HTTP 状态。响应体已截断保存，不包含请求头。
 */
public final class YoAiHttpException extends YoAiException {

    private static final DateTimeFormatter RFC_850_FORMATTER = DateTimeFormatter.ofPattern(
            "EEEE, dd-MMM-yy HH:mm:ss zzz", Locale.US).withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter ASCTIME_FORMATTER = new DateTimeFormatterBuilder()
            .parseCaseInsensitive()
            .appendPattern("EEE MMM ")
            .padNext(2)
            .appendPattern("d HH:mm:ss yyyy")
            .toFormatter(Locale.US)
            .withZone(ZoneOffset.UTC);

    private final int statusCode;
    @Nullable
    private final String requestId;
    @Nullable
    private final String errorType;
    @Nullable
    private final String responseBody;
    private final long retryAfterMs;

    public YoAiHttpException(
            @Nullable String message,
            int statusCode,
            @Nullable String requestId,
            @Nullable String errorType,
            @Nullable String responseBody) {
        this(message, statusCode, requestId, errorType, responseBody, -1L);
    }

    public YoAiHttpException(
            @Nullable String message,
            int statusCode,
            @Nullable String requestId,
            @Nullable String errorType,
            @Nullable String responseBody,
            long retryAfterMs) {
        super(message, null);
        this.statusCode = statusCode;
        this.requestId = requestId;
        this.errorType = errorType;
        this.responseBody = responseBody;
        this.retryAfterMs = retryAfterMs < 0L ? -1L : retryAfterMs;
    }

    public int statusCode() {
        return statusCode;
    }

    @Nullable
    public String requestId() {
        return requestId;
    }

    @Nullable
    public String errorType() {
        return errorType;
    }

    @Nullable
    public String responseBody() {
        return responseBody;
    }

    /**
     * 从 HTTP {@code Retry-After} 响应头解析出的建议重试等待毫秒数；未提供或无法解析时为 {@code -1}。
     */
    public long retryAfterMs() {
        return retryAfterMs;
    }

    /**
     * 解析标准 HTTP {@code Retry-After} 头（支持十进制秒数或 HTTP-date），无法解析返回 {@code -1}。
     */
    public static long parseRetryAfterMs(@Nullable String headerValue) {
        return parseRetryAfterMs(headerValue, System.currentTimeMillis());
    }

    /**
     * 使用指定当前时间戳解析标准 HTTP {@code Retry-After} 头（支持十进制秒数或 HTTP-date），
     * 无法解析返回 {@code -1}，已过期的 HTTP-date 返回 {@code 0}。
     */
    public static long parseRetryAfterMs(@Nullable String headerValue, long nowMillis) {
        if (headerValue == null) {
            return -1L;
        }
        String trimmed = headerValue.trim();
        if (trimmed.isEmpty()) {
            return -1L;
        }
        try {
            long seconds = Long.parseLong(trimmed);
            if (seconds < 0L) {
                return -1L;
            }
            if (seconds > Long.MAX_VALUE / 1000L) {
                return Long.MAX_VALUE;
            }
            return seconds * 1000L;
        } catch (NumberFormatException ignored) {
            // Try decimal seconds or HTTP-date below.
        }
        try {
            double seconds = Double.parseDouble(trimmed);
            if (!Double.isFinite(seconds) || seconds < 0.0d) {
                return -1L;
            }
            double millis = seconds * 1000.0d;
            return millis >= (double) Long.MAX_VALUE ? Long.MAX_VALUE : Math.round(millis);
        } catch (NumberFormatException ignored) {
            // Fall through to HTTP-date parsing.
        }
        Long targetMillis = parseHttpDateMillis(trimmed);
        if (targetMillis == null) {
            return -1L;
        }
        return Math.max(0L, targetMillis - nowMillis);
    }

    @Nullable
    private static Long parseHttpDateMillis(String value) {
        DateTimeFormatter[] formatters = {
                DateTimeFormatter.RFC_1123_DATE_TIME,
                RFC_850_FORMATTER,
                ASCTIME_FORMATTER
        };
        for (DateTimeFormatter formatter : formatters) {
            try {
                return ZonedDateTime.parse(value, formatter).toInstant().toEpochMilli();
            } catch (DateTimeParseException ignored) {
                // Try next HTTP-date format.
            }
        }
        return null;
    }
}
