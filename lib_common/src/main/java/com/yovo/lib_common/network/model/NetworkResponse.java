package com.yovo.lib_common.network.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/**
 * 统一 HTTP 响应模型。非流式响应已缓冲字节；流式响应持有 {@link InputStream} 需调用方关闭。
 */
public final class NetworkResponse implements AutoCloseable {

    private final int statusCode;
    @Nullable
    private final String statusMessage;
    @NonNull
    private final String url;
    @NonNull
    private final NetworkHeaders headers;
    @Nullable
    private final byte[] bodyBytes;
    @Nullable
    private final InputStream bodyStream;
    private final boolean fromCache;
    @Nullable
    private final String protocol;
    @Nullable
    private final NetworkMetrics metrics;
    @Nullable
    private final Closeable closeable;

    public NetworkResponse(
            int statusCode,
            @Nullable String statusMessage,
            @NonNull String url,
            @NonNull NetworkHeaders headers,
            @Nullable byte[] bodyBytes,
            @Nullable InputStream bodyStream,
            boolean fromCache,
            @Nullable String protocol,
            @Nullable NetworkMetrics metrics,
            @Nullable Closeable closeable) {
        this.statusCode = statusCode;
        this.statusMessage = statusMessage;
        this.url = Objects.requireNonNull(url, "url");
        this.headers = Objects.requireNonNull(headers, "headers");
        this.bodyBytes = bodyBytes == null ? null : bodyBytes.clone();
        this.bodyStream = bodyStream;
        this.fromCache = fromCache;
        this.protocol = protocol;
        this.metrics = metrics;
        this.closeable = closeable;
    }

    public int statusCode() {
        return statusCode;
    }

    @Nullable
    public String statusMessage() {
        return statusMessage;
    }

    public boolean isSuccessful() {
        return statusCode >= 200 && statusCode < 300;
    }

    @NonNull
    public String url() {
        return url;
    }

    @NonNull
    public NetworkHeaders headers() {
        return headers;
    }

    @Nullable
    public String header(@NonNull String name) {
        return headers.first(name);
    }

    @Nullable
    public String contentType() {
        return headers.first("Content-Type");
    }

    @Nullable
    public String requestId() {
        return headers.requestId();
    }

    @Nullable
    public Long retryAfterMillis() {
        return headers.retryAfterMillis();
    }

    @NonNull
    public byte[] bodyBytes() {
        return bodyBytes == null ? new byte[0] : bodyBytes.clone();
    }

    @NonNull
    public String bodyString() {
        if (bodyBytes == null || bodyBytes.length == 0) {
            return "";
        }
        return new String(bodyBytes, StandardCharsets.UTF_8);
    }

    @Nullable
    public InputStream bodyStream() {
        return bodyStream;
    }

    public boolean fromCache() {
        return fromCache;
    }

    @Nullable
    public String protocol() {
        return protocol;
    }

    @Nullable
    public NetworkMetrics metrics() {
        return metrics;
    }

    @Override
    public void close() {
        if (bodyStream != null) {
            try {
                bodyStream.close();
            } catch (IOException ignored) {
                // Closing a cancelled or finished stream may throw IOException.
            }
        }
        if (closeable != null) {
            try {
                closeable.close();
            } catch (IOException ignored) {
                // Already releasing response resources.
            }
        }
    }

    public void closeQuietly() {
        try {
            close();
        } catch (RuntimeException ignored) {
            // Caller is exiting request handling.
        }
    }
}
