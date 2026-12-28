package com.yovo.lib_common.network.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * 统一网络异常。保留原始 {@link Throwable} 因果链（包括 IOException / InterruptedIOException），
 * 并附带结构化错误分类与 HTTP 上下文信息。
 */
public final class NetworkException extends RuntimeException {

    private final NetworkErrorKind kind;
    private final int statusCode;
    @Nullable
    private final String requestId;
    @Nullable
    private final String responseBody;
    @Nullable
    private final Long retryAfterMillis;
    @Nullable
    private final String url;

    public NetworkException(
            @NonNull NetworkErrorKind kind,
            @Nullable String message,
            @Nullable Throwable cause,
            int statusCode,
            @Nullable String requestId,
            @Nullable String responseBody,
            @Nullable Long retryAfterMillis,
            @Nullable String url) {
        super(message == null || message.isBlank() ? kind.name() : message, cause);
        this.kind = kind;
        this.statusCode = statusCode;
        this.requestId = requestId;
        this.responseBody = responseBody;
        this.retryAfterMillis = retryAfterMillis;
        this.url = url;
    }

    @NonNull
    public static NetworkException cancelled(@Nullable String url, @Nullable Throwable cause) {
        return new NetworkException(
                NetworkErrorKind.CANCELLED, "Request cancelled", cause, 0, null, null, null, url);
    }

    @NonNull
    public static NetworkException timeout(@Nullable String message, @Nullable String url, @Nullable Throwable cause) {
        return new NetworkException(
                NetworkErrorKind.TIMEOUT, message == null ? "Request timed out" : message,
                cause, 0, null, null, null, url);
    }

    @NonNull
    public static NetworkException http(
            int statusCode,
            @Nullable String message,
            @Nullable String requestId,
            @Nullable String responseBody,
            @Nullable Long retryAfterMillis,
            @Nullable String url) {
        String effective = (message == null || message.isBlank()) ? "HTTP " + statusCode : message;
        return new NetworkException(
                NetworkErrorKind.HTTP, effective, null, statusCode, requestId, responseBody, retryAfterMillis, url);
    }

    @NonNull
    public static NetworkException io(
            @NonNull NetworkErrorKind kind,
            @Nullable String message,
            @Nullable String url,
            @Nullable Throwable cause) {
        return new NetworkException(kind, message, cause, 0, null, null, null, url);
    }

    @NonNull
    public NetworkErrorKind kind() {
        return kind;
    }

    public int statusCode() {
        return statusCode;
    }

    @Nullable
    public String requestId() {
        return requestId;
    }

    @Nullable
    public String responseBody() {
        return responseBody;
    }

    @Nullable
    public Long retryAfterMillis() {
        return retryAfterMillis;
    }

    @Nullable
    public String url() {
        return url;
    }

    public boolean isCancelled() {
        return kind == NetworkErrorKind.CANCELLED;
    }

    public boolean isTimeout() {
        return kind == NetworkErrorKind.TIMEOUT;
    }
}
