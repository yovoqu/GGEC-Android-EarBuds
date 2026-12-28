package com.yovo.lib_common.network.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * 单次 HTTP 调用的耗时与字节指标快照。
 */
public final class NetworkMetrics {

    @NonNull
    private final String url;
    @NonNull
    private final String method;
    private final int statusCode;
    @Nullable
    private final String protocol;
    private final long dnsMillis;
    private final long connectMillis;
    private final long tlsMillis;
    private final long requestMillis;
    private final long responseMillis;
    private final long totalMillis;
    private final long requestBytes;
    private final long responseBytes;
    private final boolean fromCache;

    public NetworkMetrics(
            @NonNull String url,
            @NonNull String method,
            int statusCode,
            @Nullable String protocol,
            long dnsMillis,
            long connectMillis,
            long tlsMillis,
            long requestMillis,
            long responseMillis,
            long totalMillis,
            long requestBytes,
            long responseBytes,
            boolean fromCache) {
        this.url = url;
        this.method = method;
        this.statusCode = statusCode;
        this.protocol = protocol;
        this.dnsMillis = Math.max(0L, dnsMillis);
        this.connectMillis = Math.max(0L, connectMillis);
        this.tlsMillis = Math.max(0L, tlsMillis);
        this.requestMillis = Math.max(0L, requestMillis);
        this.responseMillis = Math.max(0L, responseMillis);
        this.totalMillis = Math.max(0L, totalMillis);
        this.requestBytes = Math.max(0L, requestBytes);
        this.responseBytes = Math.max(0L, responseBytes);
        this.fromCache = fromCache;
    }

    @NonNull
    public String url() {
        return url;
    }

    @NonNull
    public String method() {
        return method;
    }

    public int statusCode() {
        return statusCode;
    }

    @Nullable
    public String protocol() {
        return protocol;
    }

    public long dnsMillis() {
        return dnsMillis;
    }

    public long connectMillis() {
        return connectMillis;
    }

    public long tlsMillis() {
        return tlsMillis;
    }

    public long requestMillis() {
        return requestMillis;
    }

    public long responseMillis() {
        return responseMillis;
    }

    public long totalMillis() {
        return totalMillis;
    }

    public long requestBytes() {
        return requestBytes;
    }

    public long responseBytes() {
        return responseBytes;
    }

    public boolean fromCache() {
        return fromCache;
    }

    @NonNull
    @Override
    public String toString() {
        return "NetworkMetrics{" + method + " " + url + " -> " + statusCode
                + " total=" + totalMillis + "ms dns=" + dnsMillis + "ms connect=" + connectMillis
                + "ms tls=" + tlsMillis + "ms reqB=" + requestBytes + " resB=" + responseBytes
                + " cache=" + fromCache + "}";
    }
}
