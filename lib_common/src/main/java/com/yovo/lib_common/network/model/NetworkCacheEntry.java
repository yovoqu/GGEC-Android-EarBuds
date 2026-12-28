package com.yovo.lib_common.network.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * 应用层缓存条目快照。
 */
public final class NetworkCacheEntry {

    private final int statusCode;
    @Nullable
    private final String statusMessage;
    private final NetworkHeaders headers;
    private final byte[] body;
    private final long storedAtMillis;
    private final long expiresAtMillis;

    public NetworkCacheEntry(
            int statusCode,
            @Nullable String statusMessage,
            @NonNull NetworkHeaders headers,
            @NonNull byte[] body,
            long storedAtMillis,
            long expiresAtMillis) {
        this.statusCode = statusCode;
        this.statusMessage = statusMessage;
        this.headers = Objects.requireNonNull(headers, "headers");
        this.body = Objects.requireNonNull(body, "body").clone();
        this.storedAtMillis = storedAtMillis;
        this.expiresAtMillis = expiresAtMillis;
    }

    public int statusCode() {
        return statusCode;
    }

    @Nullable
    public String statusMessage() {
        return statusMessage;
    }

    @NonNull
    public NetworkHeaders headers() {
        return headers;
    }

    @NonNull
    public byte[] body() {
        return body.clone();
    }

    public int byteSize() {
        return body.length;
    }

    public long storedAtMillis() {
        return storedAtMillis;
    }

    public long expiresAtMillis() {
        return expiresAtMillis;
    }

    public boolean isExpired(long nowMillis) {
        return expiresAtMillis > 0L && nowMillis >= expiresAtMillis;
    }
}
