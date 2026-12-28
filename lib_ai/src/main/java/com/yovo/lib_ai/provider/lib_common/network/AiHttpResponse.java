package com.yovo.lib_ai.provider.lib_common.network;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 统一 HTTP 响应快照，不暴露 lib_common 或 OkHttp 类型。
 */
public final class AiHttpResponse {

    private final int statusCode;
    @Nullable
    private final String requestId;
    @Nullable
    private final String contentType;
    @Nullable
    private final Long retryAfterMillis;
    private final byte[] bodyBytes;
    private final Map<String, String> headers;

    public AiHttpResponse(
            int statusCode,
            @Nullable String requestId,
            @Nullable String contentType,
            @Nullable Long retryAfterMillis,
            @Nullable byte[] bodyBytes,
            @Nullable Map<String, String> headers) {
        this.statusCode = statusCode;
        this.requestId = requestId;
        this.contentType = contentType;
        this.retryAfterMillis = retryAfterMillis;
        this.bodyBytes = bodyBytes == null ? new byte[0] : bodyBytes.clone();
        this.headers = (headers == null || headers.isEmpty())
                ? Collections.emptyMap()
                : Collections.unmodifiableMap(new LinkedHashMap<>(headers));
    }

    public int statusCode() {
        return statusCode;
    }

    public boolean isSuccessful() {
        return statusCode >= 200 && statusCode < 300;
    }

    @Nullable
    public String requestId() {
        return requestId;
    }

    @Nullable
    public String contentType() {
        return contentType;
    }

    @Nullable
    public Long retryAfterMillis() {
        return retryAfterMillis;
    }

    @NonNull
    public byte[] bodyBytes() {
        return bodyBytes.clone();
    }

    @NonNull
    public String bodyString() {
        return bodyBytes.length == 0 ? "" : new String(bodyBytes, StandardCharsets.UTF_8);
    }

    @NonNull
    public Map<String, String> headers() {
        return headers;
    }

    @Nullable
    public String header(@NonNull String name) {
        String direct = headers.get(name);
        if (direct != null) {
            return direct;
        }
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue();
            }
        }
        return null;
    }
}
