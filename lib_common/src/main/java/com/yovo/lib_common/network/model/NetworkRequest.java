package com.yovo.lib_common.network.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.network.api.NetworkProgressListener;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 不可变 HTTP 请求模型。
 */
public final class NetworkRequest {

    public static final int DEFAULT_MAX_ERROR_BODY_BYTES = 8192;

    private final HttpMethod method;
    private final String url;
    @Nullable
    private final String domainName;
    private final Map<String, String> queryParams;
    private final NetworkHeaders headers;
    @Nullable
    private final NetworkBody body;
    @Nullable
    private final Object tag;
    @Nullable
    private final String idempotencyKey;
    @Nullable
    private final Long callTimeoutMillis;
    @Nullable
    private final Long connectTimeoutMillis;
    @Nullable
    private final Long readTimeoutMillis;
    @Nullable
    private final Long writeTimeoutMillis;
    @Nullable
    private final NetworkRetryPolicy retryPolicy;
    private final NetworkCachePolicy cachePolicy;
    private final boolean gzipRequest;
    private final boolean streamResponse;
    private final int maxErrorBodyBytes;
    @Nullable
    private final NetworkProgressListener uploadProgressListener;
    @Nullable
    private final NetworkProgressListener downloadProgressListener;
    @Nullable
    private final NetworkCancelToken cancelToken;

    private NetworkRequest(Builder builder) {
        this.method = builder.method;
        this.url = builder.url;
        this.domainName = builder.domainName;
        this.queryParams = Collections.unmodifiableMap(new LinkedHashMap<>(builder.queryParams));
        this.headers = builder.headersBuilder.build();
        this.body = builder.body;
        this.tag = builder.tag;
        this.idempotencyKey = builder.idempotencyKey;
        this.callTimeoutMillis = builder.callTimeoutMillis;
        this.connectTimeoutMillis = builder.connectTimeoutMillis;
        this.readTimeoutMillis = builder.readTimeoutMillis;
        this.writeTimeoutMillis = builder.writeTimeoutMillis;
        this.retryPolicy = builder.retryPolicy;
        this.cachePolicy = builder.cachePolicy;
        this.gzipRequest = builder.gzipRequest;
        this.streamResponse = builder.streamResponse;
        this.maxErrorBodyBytes = builder.maxErrorBodyBytes;
        this.uploadProgressListener = builder.uploadProgressListener;
        this.downloadProgressListener = builder.downloadProgressListener;
        this.cancelToken = builder.cancelToken;
    }

    @NonNull
    public static Builder get(@NonNull String url) {
        return new Builder(HttpMethod.GET, url);
    }

    @NonNull
    public static Builder post(@NonNull String url) {
        return new Builder(HttpMethod.POST, url);
    }

    @NonNull
    public static Builder put(@NonNull String url) {
        return new Builder(HttpMethod.PUT, url);
    }

    @NonNull
    public static Builder patch(@NonNull String url) {
        return new Builder(HttpMethod.PATCH, url);
    }

    @NonNull
    public static Builder delete(@NonNull String url) {
        return new Builder(HttpMethod.DELETE, url);
    }

    @NonNull
    public static Builder head(@NonNull String url) {
        return new Builder(HttpMethod.HEAD, url);
    }

    @NonNull
    public static Builder builder(@NonNull HttpMethod method, @NonNull String url) {
        return new Builder(method, url);
    }

    @NonNull
    public HttpMethod method() {
        return method;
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
    public Map<String, String> queryParams() {
        return queryParams;
    }

    @NonNull
    public NetworkHeaders headers() {
        return headers;
    }

    @Nullable
    public NetworkBody body() {
        return body;
    }

    @Nullable
    public Object tag() {
        return tag;
    }

    @Nullable
    public String idempotencyKey() {
        return idempotencyKey;
    }

    @Nullable
    public Long callTimeoutMillis() {
        return callTimeoutMillis;
    }

    @Nullable
    public Long connectTimeoutMillis() {
        return connectTimeoutMillis;
    }

    @Nullable
    public Long readTimeoutMillis() {
        return readTimeoutMillis;
    }

    @Nullable
    public Long writeTimeoutMillis() {
        return writeTimeoutMillis;
    }

    @Nullable
    public NetworkRetryPolicy retryPolicy() {
        return retryPolicy;
    }

    @NonNull
    public NetworkCachePolicy cachePolicy() {
        return cachePolicy;
    }

    public boolean gzipRequest() {
        return gzipRequest;
    }

    public boolean streamResponse() {
        return streamResponse;
    }

    public int maxErrorBodyBytes() {
        return maxErrorBodyBytes;
    }

    @Nullable
    public NetworkProgressListener uploadProgressListener() {
        return uploadProgressListener;
    }

    @Nullable
    public NetworkProgressListener downloadProgressListener() {
        return downloadProgressListener;
    }

    @Nullable
    public NetworkCancelToken cancelToken() {
        return cancelToken;
    }

    @NonNull
    public Builder toBuilder() {
        Builder builder = new Builder(method, url);
        builder.domainName = domainName;
        builder.queryParams.putAll(queryParams);
        builder.headersBuilder.putAll(headers);
        builder.body = body;
        builder.tag = tag;
        builder.idempotencyKey = idempotencyKey;
        builder.callTimeoutMillis = callTimeoutMillis;
        builder.connectTimeoutMillis = connectTimeoutMillis;
        builder.readTimeoutMillis = readTimeoutMillis;
        builder.writeTimeoutMillis = writeTimeoutMillis;
        builder.retryPolicy = retryPolicy;
        builder.cachePolicy = cachePolicy;
        builder.gzipRequest = gzipRequest;
        builder.streamResponse = streamResponse;
        builder.maxErrorBodyBytes = maxErrorBodyBytes;
        builder.uploadProgressListener = uploadProgressListener;
        builder.downloadProgressListener = downloadProgressListener;
        builder.cancelToken = cancelToken;
        return builder;
    }

    public static final class Builder {
        private HttpMethod method;
        private String url;
        @Nullable
        private String domainName;
        private final Map<String, String> queryParams = new LinkedHashMap<>();
        private final NetworkHeaders.Builder headersBuilder = NetworkHeaders.builder();
        @Nullable
        private NetworkBody body;
        @Nullable
        private Object tag;
        @Nullable
        private String idempotencyKey;
        @Nullable
        private Long callTimeoutMillis;
        @Nullable
        private Long connectTimeoutMillis;
        @Nullable
        private Long readTimeoutMillis;
        @Nullable
        private Long writeTimeoutMillis;
        @Nullable
        private NetworkRetryPolicy retryPolicy;
        private NetworkCachePolicy cachePolicy = NetworkCachePolicy.noCache();
        private boolean gzipRequest;
        private boolean streamResponse;
        private int maxErrorBodyBytes = DEFAULT_MAX_ERROR_BODY_BYTES;
        @Nullable
        private NetworkProgressListener uploadProgressListener;
        @Nullable
        private NetworkProgressListener downloadProgressListener;
        @Nullable
        private NetworkCancelToken cancelToken;

        private Builder(@NonNull HttpMethod method, @NonNull String url) {
            this.method = Objects.requireNonNull(method, "method");
            this.url = requireNonBlank(url, "url");
        }

        @NonNull
        public Builder method(@NonNull HttpMethod method) {
            this.method = Objects.requireNonNull(method, "method");
            return this;
        }

        @NonNull
        public Builder url(@NonNull String url) {
            this.url = requireNonBlank(url, "url");
            return this;
        }

        @NonNull
        public Builder domainName(@Nullable String domainName) {
            this.domainName = (domainName == null || domainName.isBlank()) ? null : domainName;
            return this;
        }

        @NonNull
        public Builder query(@NonNull String name, @NonNull String value) {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(value, "value");
            queryParams.put(name, value);
            return this;
        }

        @NonNull
        public Builder queryParams(@Nullable Map<String, String> params) {
            if (params != null) {
                for (Map.Entry<String, String> entry : params.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null) {
                        queryParams.put(entry.getKey(), entry.getValue());
                    }
                }
            }
            return this;
        }

        @NonNull
        public Builder header(@NonNull String name, @NonNull String value) {
            headersBuilder.set(name, value);
            return this;
        }

        @NonNull
        public Builder addHeader(@NonNull String name, @NonNull String value) {
            headersBuilder.add(name, value);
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
        public Builder body(@Nullable NetworkBody body) {
            this.body = body;
            return this;
        }

        @NonNull
        public Builder jsonBody(@NonNull String json) {
            this.body = NetworkBody.json(json);
            return this;
        }

        @NonNull
        public Builder tag(@Nullable Object tag) {
            this.tag = tag;
            return this;
        }

        @NonNull
        public Builder idempotencyKey(@Nullable String idempotencyKey) {
            this.idempotencyKey = (idempotencyKey == null || idempotencyKey.isBlank()) ? null : idempotencyKey;
            return this;
        }

        @NonNull
        public Builder callTimeoutMillis(@Nullable Long callTimeoutMillis) {
            this.callTimeoutMillis = checkPositiveOrNull(callTimeoutMillis, "callTimeoutMillis");
            return this;
        }

        @NonNull
        public Builder connectTimeoutMillis(@Nullable Long connectTimeoutMillis) {
            this.connectTimeoutMillis = checkPositiveOrNull(connectTimeoutMillis, "connectTimeoutMillis");
            return this;
        }

        @NonNull
        public Builder readTimeoutMillis(@Nullable Long readTimeoutMillis) {
            this.readTimeoutMillis = checkPositiveOrNull(readTimeoutMillis, "readTimeoutMillis");
            return this;
        }

        @NonNull
        public Builder writeTimeoutMillis(@Nullable Long writeTimeoutMillis) {
            this.writeTimeoutMillis = checkPositiveOrNull(writeTimeoutMillis, "writeTimeoutMillis");
            return this;
        }

        @NonNull
        public Builder retryPolicy(@Nullable NetworkRetryPolicy retryPolicy) {
            this.retryPolicy = retryPolicy;
            return this;
        }

        @NonNull
        public Builder cachePolicy(@NonNull NetworkCachePolicy cachePolicy) {
            this.cachePolicy = Objects.requireNonNull(cachePolicy, "cachePolicy");
            return this;
        }

        @NonNull
        public Builder gzipRequest(boolean gzipRequest) {
            this.gzipRequest = gzipRequest;
            return this;
        }

        @NonNull
        public Builder streamResponse(boolean streamResponse) {
            this.streamResponse = streamResponse;
            return this;
        }

        @NonNull
        public Builder maxErrorBodyBytes(int maxErrorBodyBytes) {
            if (maxErrorBodyBytes < 0) {
                throw new IllegalArgumentException("maxErrorBodyBytes must be >= 0");
            }
            this.maxErrorBodyBytes = maxErrorBodyBytes;
            return this;
        }

        @NonNull
        public Builder uploadProgressListener(@Nullable NetworkProgressListener listener) {
            this.uploadProgressListener = listener;
            return this;
        }

        @NonNull
        public Builder downloadProgressListener(@Nullable NetworkProgressListener listener) {
            this.downloadProgressListener = listener;
            return this;
        }

        @NonNull
        public Builder cancelToken(@Nullable NetworkCancelToken cancelToken) {
            this.cancelToken = cancelToken;
            return this;
        }

        @NonNull
        public NetworkRequest build() {
            return new NetworkRequest(this);
        }

        @NonNull
        private static String requireNonBlank(@Nullable String value, String name) {
            if (value == null || value.isBlank()) {
                throw new IllegalArgumentException(name + " must not be blank");
            }
            return value;
        }

        @Nullable
        private static Long checkPositiveOrNull(@Nullable Long value, String name) {
            if (value != null && value <= 0L) {
                throw new IllegalArgumentException(name + " must be > 0");
            }
            return value;
        }
    }
}
