package com.yovo.lib_common.network.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Map;
import java.util.Objects;

/**
 * 不可变 WebSocket 建连请求模型。
 */
public final class NetworkWebSocketRequest {

    private final String url;
    @Nullable
    private final String domainName;
    private final NetworkHeaders headers;
    @Nullable
    private final Long pingIntervalMillis;
    @Nullable
    private final Long connectTimeoutMillis;
    @Nullable
    private final Object tag;

    private NetworkWebSocketRequest(Builder builder) {
        this.url = builder.url;
        this.domainName = builder.domainName;
        this.headers = builder.headersBuilder.build();
        this.pingIntervalMillis = builder.pingIntervalMillis;
        this.connectTimeoutMillis = builder.connectTimeoutMillis;
        this.tag = builder.tag;
    }

    @NonNull
    public static Builder builder(@NonNull String url) {
        return new Builder(url);
    }

    @NonNull
    public String url() {
        return url;
    }

    @Nullable
    public String domainName() {
        return domainName;
    }

    @NonNull
    public NetworkHeaders headers() {
        return headers;
    }

    @Nullable
    public Long pingIntervalMillis() {
        return pingIntervalMillis;
    }

    @Nullable
    public Long connectTimeoutMillis() {
        return connectTimeoutMillis;
    }

    @Nullable
    public Object tag() {
        return tag;
    }

    public static final class Builder {
        private final String url;
        @Nullable
        private String domainName;
        private final NetworkHeaders.Builder headersBuilder = NetworkHeaders.builder();
        @Nullable
        private Long pingIntervalMillis;
        @Nullable
        private Long connectTimeoutMillis;
        @Nullable
        private Object tag;

        private Builder(@NonNull String url) {
            if (url == null || url.isBlank()) {
                throw new IllegalArgumentException("url must not be blank");
            }
            this.url = url;
        }

        @NonNull
        public Builder domainName(@Nullable String domainName) {
            this.domainName = (domainName == null || domainName.isBlank()) ? null : domainName;
            return this;
        }

        @NonNull
        public Builder header(@NonNull String name, @NonNull String value) {
            headersBuilder.set(name, value);
            return this;
        }

        @NonNull
        public Builder headers(@Nullable Map<String, String> headers) {
            headersBuilder.putAll(headers);
            return this;
        }

        @NonNull
        public Builder headers(@Nullable NetworkHeaders headers) {
            headersBuilder.putAll(headers);
            return this;
        }

        @NonNull
        public Builder pingIntervalMillis(@Nullable Long pingIntervalMillis) {
            if (pingIntervalMillis != null && pingIntervalMillis < 0L) {
                throw new IllegalArgumentException("pingIntervalMillis must be >= 0");
            }
            this.pingIntervalMillis = pingIntervalMillis;
            return this;
        }

        @NonNull
        public Builder connectTimeoutMillis(@Nullable Long connectTimeoutMillis) {
            if (connectTimeoutMillis != null && connectTimeoutMillis <= 0L) {
                throw new IllegalArgumentException("connectTimeoutMillis must be > 0");
            }
            this.connectTimeoutMillis = connectTimeoutMillis;
            return this;
        }

        @NonNull
        public Builder tag(@Nullable Object tag) {
            this.tag = Objects.requireNonNull(tag, "tag");
            return this;
        }

        @NonNull
        public NetworkWebSocketRequest build() {
            return new NetworkWebSocketRequest(this);
        }
    }
}
