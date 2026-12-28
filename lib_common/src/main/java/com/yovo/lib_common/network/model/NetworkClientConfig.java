package com.yovo.lib_common.network.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.network.api.NetworkAuthenticator;
import com.yovo.lib_common.network.api.NetworkCacheStore;
import com.yovo.lib_common.network.api.NetworkCookieStore;
import com.yovo.lib_common.network.api.NetworkDns;
import com.yovo.lib_common.network.api.NetworkInterceptor;
import com.yovo.lib_common.network.api.NetworkLogger;
import com.yovo.lib_common.network.api.NetworkMetricsListener;
import com.yovo.lib_common.network.api.NetworkRetryListener;
import com.yovo.lib_common.network.api.NetworkSleeper;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Executor;

/**
 * 网络客户端完整配置，支持 {@link #toBuilder()} 派生共享连接池的子客户端。
 */
public final class NetworkClientConfig {

    private static final long DEFAULT_CONNECT_TIMEOUT_MS = 15_000L;
    private static final long DEFAULT_READ_TIMEOUT_MS = 30_000L;
    private static final long DEFAULT_WRITE_TIMEOUT_MS = 30_000L;
    private static final long DEFAULT_CALL_TIMEOUT_MS = 0L;
    private static final long DEFAULT_PING_INTERVAL_MS = 0L;
    private static final long DEFAULT_HTTP_CACHE_MAX_BYTES = 10L * 1024L * 1024L;

    @Nullable
    private final String baseUrl;
    private final Map<String, String> domains;
    private final Map<String, String> defaultQueryParams;
    private final NetworkHeaders defaultHeaders;
    private final Set<String> redactedHeaders;
    private final long connectTimeoutMillis;
    private final long readTimeoutMillis;
    private final long writeTimeoutMillis;
    private final long callTimeoutMillis;
    private final long pingIntervalMillis;
    private final boolean followRedirects;
    private final boolean followSslRedirects;
    private final boolean retryOnConnectionFailure;
    private final NetworkRetryPolicy retryPolicy;
    private final NetworkWebSocketReconnectPolicy webSocketReconnectPolicy;
    private final NetworkLogLevel logLevel;
    @Nullable
    private final NetworkLogger logger;
    private final List<NetworkInterceptor> interceptors;
    @Nullable
    private final NetworkAuthenticator authenticator;
    @Nullable
    private final NetworkRetryListener retryListener;
    @Nullable
    private final Executor callbackExecutor;
    @Nullable
    private final NetworkCookieStore cookieStore;
    @Nullable
    private final NetworkCacheStore cacheStore;
    @Nullable
    private final File httpCacheDir;
    private final long httpCacheMaxBytes;
    @Nullable
    private final NetworkDns dns;
    @Nullable
    private final NetworkSslConfig sslConfig;
    @Nullable
    private final NetworkProxyConfig proxyConfig;
    @Nullable
    private final NetworkMetricsListener metricsListener;
    @Nullable
    private final NetworkSleeper sleeper;
    private final int maxRequests;
    private final int maxRequestsPerHost;
    private final int maxIdleConnections;
    private final long keepAliveDurationMillis;
    private final long progressRefreshIntervalMillis;

    private NetworkClientConfig(Builder builder) {
        this.baseUrl = builder.baseUrl;
        this.domains = Collections.unmodifiableMap(new LinkedHashMap<>(builder.domains));
        this.defaultQueryParams = Collections.unmodifiableMap(new LinkedHashMap<>(builder.defaultQueryParams));
        this.defaultHeaders = builder.defaultHeaders.build();
        this.redactedHeaders = Collections.unmodifiableSet(new LinkedHashSet<>(builder.redactedHeaders));
        this.connectTimeoutMillis = builder.connectTimeoutMillis;
        this.readTimeoutMillis = builder.readTimeoutMillis;
        this.writeTimeoutMillis = builder.writeTimeoutMillis;
        this.callTimeoutMillis = builder.callTimeoutMillis;
        this.pingIntervalMillis = builder.pingIntervalMillis;
        this.followRedirects = builder.followRedirects;
        this.followSslRedirects = builder.followSslRedirects;
        this.retryOnConnectionFailure = builder.retryOnConnectionFailure;
        this.retryPolicy = builder.retryPolicy;
        this.webSocketReconnectPolicy = builder.webSocketReconnectPolicy;
        this.logLevel = builder.logLevel;
        this.logger = builder.logger;
        this.interceptors = Collections.unmodifiableList(new ArrayList<>(builder.interceptors));
        this.authenticator = builder.authenticator;
        this.retryListener = builder.retryListener;
        this.callbackExecutor = builder.callbackExecutor;
        this.cookieStore = builder.cookieStore;
        this.cacheStore = builder.cacheStore;
        this.httpCacheDir = builder.httpCacheDir;
        this.httpCacheMaxBytes = builder.httpCacheMaxBytes;
        this.dns = builder.dns;
        this.sslConfig = builder.sslConfig;
        this.proxyConfig = builder.proxyConfig;
        this.metricsListener = builder.metricsListener;
        this.sleeper = builder.sleeper;
        this.maxRequests = builder.maxRequests;
        this.maxRequestsPerHost = builder.maxRequestsPerHost;
        this.maxIdleConnections = builder.maxIdleConnections;
        this.keepAliveDurationMillis = builder.keepAliveDurationMillis;
        this.progressRefreshIntervalMillis = builder.progressRefreshIntervalMillis;
    }

    @NonNull
    public static NetworkClientConfig defaults() {
        return new Builder().build();
    }

    @NonNull
    public static Builder builder() {
        return new Builder();
    }

    @Nullable
    public String baseUrl() {
        return baseUrl;
    }

    @NonNull
    public Map<String, String> domains() {
        return domains;
    }

    @NonNull
    public Map<String, String> defaultQueryParams() {
        return defaultQueryParams;
    }

    @NonNull
    public NetworkHeaders defaultHeaders() {
        return defaultHeaders;
    }

    @NonNull
    public Set<String> redactedHeaders() {
        return redactedHeaders;
    }

    public long connectTimeoutMillis() {
        return connectTimeoutMillis;
    }

    public long readTimeoutMillis() {
        return readTimeoutMillis;
    }

    public long writeTimeoutMillis() {
        return writeTimeoutMillis;
    }

    public long callTimeoutMillis() {
        return callTimeoutMillis;
    }

    public long pingIntervalMillis() {
        return pingIntervalMillis;
    }

    public boolean followRedirects() {
        return followRedirects;
    }

    public boolean followSslRedirects() {
        return followSslRedirects;
    }

    public boolean retryOnConnectionFailure() {
        return retryOnConnectionFailure;
    }

    @NonNull
    public NetworkRetryPolicy retryPolicy() {
        return retryPolicy;
    }

    @NonNull
    public NetworkWebSocketReconnectPolicy webSocketReconnectPolicy() {
        return webSocketReconnectPolicy;
    }

    @NonNull
    public NetworkLogLevel logLevel() {
        return logLevel;
    }

    @Nullable
    public NetworkLogger logger() {
        return logger;
    }

    @NonNull
    public List<NetworkInterceptor> interceptors() {
        return interceptors;
    }

    @Nullable
    public NetworkAuthenticator authenticator() {
        return authenticator;
    }

    @Nullable
    public NetworkRetryListener retryListener() {
        return retryListener;
    }

    @Nullable
    public Executor callbackExecutor() {
        return callbackExecutor;
    }

    @Nullable
    public NetworkCookieStore cookieStore() {
        return cookieStore;
    }

    @Nullable
    public NetworkCacheStore cacheStore() {
        return cacheStore;
    }

    @Nullable
    public File httpCacheDir() {
        return httpCacheDir;
    }

    public long httpCacheMaxBytes() {
        return httpCacheMaxBytes;
    }

    @Nullable
    public NetworkDns dns() {
        return dns;
    }

    @Nullable
    public NetworkSslConfig sslConfig() {
        return sslConfig;
    }

    @Nullable
    public NetworkProxyConfig proxyConfig() {
        return proxyConfig;
    }

    @Nullable
    public NetworkMetricsListener metricsListener() {
        return metricsListener;
    }

    @Nullable
    public NetworkSleeper sleeper() {
        return sleeper;
    }

    public int maxRequests() {
        return maxRequests;
    }

    public int maxRequestsPerHost() {
        return maxRequestsPerHost;
    }

    public int maxIdleConnections() {
        return maxIdleConnections;
    }

    public long keepAliveDurationMillis() {
        return keepAliveDurationMillis;
    }

    public long progressRefreshIntervalMillis() {
        return progressRefreshIntervalMillis;
    }

    @NonNull
    public Builder toBuilder() {
        Builder builder = new Builder();
        builder.baseUrl = baseUrl;
        builder.domains.putAll(domains);
        builder.defaultQueryParams.putAll(defaultQueryParams);
        builder.defaultHeaders.putAll(defaultHeaders);
        builder.redactedHeaders.addAll(redactedHeaders);
        builder.connectTimeoutMillis = connectTimeoutMillis;
        builder.readTimeoutMillis = readTimeoutMillis;
        builder.writeTimeoutMillis = writeTimeoutMillis;
        builder.callTimeoutMillis = callTimeoutMillis;
        builder.pingIntervalMillis = pingIntervalMillis;
        builder.followRedirects = followRedirects;
        builder.followSslRedirects = followSslRedirects;
        builder.retryOnConnectionFailure = retryOnConnectionFailure;
        builder.retryPolicy = retryPolicy;
        builder.webSocketReconnectPolicy = webSocketReconnectPolicy;
        builder.logLevel = logLevel;
        builder.logger = logger;
        builder.interceptors.addAll(interceptors);
        builder.authenticator = authenticator;
        builder.retryListener = retryListener;
        builder.callbackExecutor = callbackExecutor;
        builder.cookieStore = cookieStore;
        builder.cacheStore = cacheStore;
        builder.httpCacheDir = httpCacheDir;
        builder.httpCacheMaxBytes = httpCacheMaxBytes;
        builder.dns = dns;
        builder.sslConfig = sslConfig;
        builder.proxyConfig = proxyConfig;
        builder.metricsListener = metricsListener;
        builder.sleeper = sleeper;
        builder.maxRequests = maxRequests;
        builder.maxRequestsPerHost = maxRequestsPerHost;
        builder.maxIdleConnections = maxIdleConnections;
        builder.keepAliveDurationMillis = keepAliveDurationMillis;
        builder.progressRefreshIntervalMillis = progressRefreshIntervalMillis;
        return builder;
    }

    public static final class Builder {
        @Nullable
        private String baseUrl;
        private final Map<String, String> domains = new LinkedHashMap<>();
        private final Map<String, String> defaultQueryParams = new LinkedHashMap<>();
        private final NetworkHeaders.Builder defaultHeaders = NetworkHeaders.builder();
        private final Set<String> redactedHeaders = new LinkedHashSet<>();
        private long connectTimeoutMillis = DEFAULT_CONNECT_TIMEOUT_MS;
        private long readTimeoutMillis = DEFAULT_READ_TIMEOUT_MS;
        private long writeTimeoutMillis = DEFAULT_WRITE_TIMEOUT_MS;
        private long callTimeoutMillis = DEFAULT_CALL_TIMEOUT_MS;
        private long pingIntervalMillis = DEFAULT_PING_INTERVAL_MS;
        private boolean followRedirects = true;
        private boolean followSslRedirects = true;
        private boolean retryOnConnectionFailure = false;
        private NetworkRetryPolicy retryPolicy = NetworkRetryPolicy.defaults();
        private NetworkWebSocketReconnectPolicy webSocketReconnectPolicy = NetworkWebSocketReconnectPolicy.disabled();
        private NetworkLogLevel logLevel = NetworkLogLevel.NONE;
        @Nullable
        private NetworkLogger logger;
        private final List<NetworkInterceptor> interceptors = new ArrayList<>();
        @Nullable
        private NetworkAuthenticator authenticator;
        @Nullable
        private NetworkRetryListener retryListener;
        @Nullable
        private Executor callbackExecutor;
        @Nullable
        private NetworkCookieStore cookieStore;
        @Nullable
        private NetworkCacheStore cacheStore;
        @Nullable
        private File httpCacheDir;
        private long httpCacheMaxBytes = DEFAULT_HTTP_CACHE_MAX_BYTES;
        @Nullable
        private NetworkDns dns;
        @Nullable
        private NetworkSslConfig sslConfig;
        @Nullable
        private NetworkProxyConfig proxyConfig;
        @Nullable
        private NetworkMetricsListener metricsListener;
        @Nullable
        private NetworkSleeper sleeper;
        private int maxRequests = 64;
        private int maxRequestsPerHost = 10;
        private int maxIdleConnections = 5;
        private long keepAliveDurationMillis = 300_000L;
        private long progressRefreshIntervalMillis = 100L;

        @NonNull
        public Builder baseUrl(@Nullable String baseUrl) {
            this.baseUrl = (baseUrl == null || baseUrl.isBlank()) ? null : baseUrl;
            return this;
        }

        @NonNull
        public Builder domain(@NonNull String name, @NonNull String baseUrl) {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(baseUrl, "baseUrl");
            domains.put(name, baseUrl);
            return this;
        }

        @NonNull
        public Builder defaultQueryParam(@NonNull String name, @NonNull String value) {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(value, "value");
            defaultQueryParams.put(name, value);
            return this;
        }

        @NonNull
        public Builder defaultQueryParams(@Nullable Map<String, String> params) {
            if (params != null) {
                for (Map.Entry<String, String> entry : params.entrySet()) {
                    if (entry.getKey() != null && entry.getValue() != null) {
                        defaultQueryParams.put(entry.getKey(), entry.getValue());
                    }
                }
            }
            return this;
        }

        @NonNull
        public Builder defaultHeader(@NonNull String name, @NonNull String value) {
            defaultHeaders.set(name, value);
            return this;
        }

        @NonNull
        public Builder defaultHeaders(@Nullable Map<String, String> headers) {
            defaultHeaders.putAll(headers);
            return this;
        }

        @NonNull
        public Builder redactHeader(@NonNull String name) {
            Objects.requireNonNull(name, "name");
            if (!name.isBlank()) {
                redactedHeaders.add(name);
            }
            return this;
        }

        @NonNull
        public Builder redactedHeaders(@Nullable Set<String> names) {
            if (names != null) {
                for (String name : names) {
                    if (name != null && !name.isBlank()) {
                        redactedHeaders.add(name);
                    }
                }
            }
            return this;
        }

        @NonNull
        public Builder connectTimeoutMillis(long millis) {
            if (millis <= 0L) {
                throw new IllegalArgumentException("connectTimeoutMillis must be > 0");
            }
            this.connectTimeoutMillis = millis;
            return this;
        }

        /** 允许为 0（例如长连接 WebSocket / SSE 流不设读超时）。 */
        @NonNull
        public Builder readTimeoutMillis(long millis) {
            if (millis < 0L) {
                throw new IllegalArgumentException("readTimeoutMillis must be >= 0");
            }
            this.readTimeoutMillis = millis;
            return this;
        }

        @NonNull
        public Builder writeTimeoutMillis(long millis) {
            if (millis < 0L) {
                throw new IllegalArgumentException("writeTimeoutMillis must be >= 0");
            }
            this.writeTimeoutMillis = millis;
            return this;
        }

        @NonNull
        public Builder callTimeoutMillis(long millis) {
            if (millis < 0L) {
                throw new IllegalArgumentException("callTimeoutMillis must be >= 0");
            }
            this.callTimeoutMillis = millis;
            return this;
        }

        @NonNull
        public Builder pingIntervalMillis(long millis) {
            if (millis < 0L) {
                throw new IllegalArgumentException("pingIntervalMillis must be >= 0");
            }
            this.pingIntervalMillis = millis;
            return this;
        }

        @NonNull
        public Builder followRedirects(boolean followRedirects) {
            this.followRedirects = followRedirects;
            return this;
        }

        @NonNull
        public Builder followSslRedirects(boolean followSslRedirects) {
            this.followSslRedirects = followSslRedirects;
            return this;
        }

        @NonNull
        public Builder retryOnConnectionFailure(boolean retryOnConnectionFailure) {
            this.retryOnConnectionFailure = retryOnConnectionFailure;
            return this;
        }

        @NonNull
        public Builder retryPolicy(@NonNull NetworkRetryPolicy retryPolicy) {
            this.retryPolicy = Objects.requireNonNull(retryPolicy, "retryPolicy");
            return this;
        }

        @NonNull
        public Builder webSocketReconnectPolicy(@NonNull NetworkWebSocketReconnectPolicy policy) {
            this.webSocketReconnectPolicy = Objects.requireNonNull(policy, "policy");
            return this;
        }

        @NonNull
        public Builder logLevel(@NonNull NetworkLogLevel logLevel) {
            this.logLevel = Objects.requireNonNull(logLevel, "logLevel");
            return this;
        }

        @NonNull
        public Builder logger(@Nullable NetworkLogger logger) {
            this.logger = logger;
            return this;
        }

        @NonNull
        public Builder addInterceptor(@NonNull NetworkInterceptor interceptor) {
            interceptors.add(Objects.requireNonNull(interceptor, "interceptor"));
            return this;
        }

        @NonNull
        public Builder clearInterceptors() {
            interceptors.clear();
            return this;
        }

        @NonNull
        public Builder authenticator(@Nullable NetworkAuthenticator authenticator) {
            this.authenticator = authenticator;
            return this;
        }

        @NonNull
        public Builder retryListener(@Nullable NetworkRetryListener retryListener) {
            this.retryListener = retryListener;
            return this;
        }

        @NonNull
        public Builder callbackExecutor(@Nullable Executor callbackExecutor) {
            this.callbackExecutor = callbackExecutor;
            return this;
        }

        @NonNull
        public Builder cookieStore(@Nullable NetworkCookieStore cookieStore) {
            this.cookieStore = cookieStore;
            return this;
        }

        @NonNull
        public Builder cacheStore(@Nullable NetworkCacheStore cacheStore) {
            this.cacheStore = cacheStore;
            return this;
        }

        @NonNull
        public Builder httpCache(@Nullable File dir, long maxBytes) {
            if (dir != null && maxBytes <= 0L) {
                throw new IllegalArgumentException("httpCache maxBytes must be > 0");
            }
            this.httpCacheDir = dir;
            this.httpCacheMaxBytes = maxBytes;
            return this;
        }

        @NonNull
        public Builder dns(@Nullable NetworkDns dns) {
            this.dns = dns;
            return this;
        }

        @NonNull
        public Builder sslConfig(@Nullable NetworkSslConfig sslConfig) {
            this.sslConfig = sslConfig;
            return this;
        }

        @NonNull
        public Builder proxyConfig(@Nullable NetworkProxyConfig proxyConfig) {
            this.proxyConfig = proxyConfig;
            return this;
        }

        @NonNull
        public Builder metricsListener(@Nullable NetworkMetricsListener listener) {
            this.metricsListener = listener;
            return this;
        }

        @NonNull
        public Builder sleeper(@Nullable NetworkSleeper sleeper) {
            this.sleeper = sleeper;
            return this;
        }

        @NonNull
        public Builder maxRequests(int maxRequests) {
            if (maxRequests <= 0) {
                throw new IllegalArgumentException("maxRequests must be > 0");
            }
            this.maxRequests = maxRequests;
            return this;
        }

        @NonNull
        public Builder maxRequestsPerHost(int maxRequestsPerHost) {
            if (maxRequestsPerHost <= 0) {
                throw new IllegalArgumentException("maxRequestsPerHost must be > 0");
            }
            this.maxRequestsPerHost = maxRequestsPerHost;
            return this;
        }

        @NonNull
        public Builder connectionPool(int maxIdleConnections, long keepAliveDurationMillis) {
            if (maxIdleConnections <= 0) {
                throw new IllegalArgumentException("maxIdleConnections must be > 0");
            }
            if (keepAliveDurationMillis <= 0L) {
                throw new IllegalArgumentException("keepAliveDurationMillis must be > 0");
            }
            this.maxIdleConnections = maxIdleConnections;
            this.keepAliveDurationMillis = keepAliveDurationMillis;
            return this;
        }

        @NonNull
        public Builder progressRefreshIntervalMillis(long millis) {
            if (millis < 0L) {
                throw new IllegalArgumentException("progressRefreshIntervalMillis must be >= 0");
            }
            this.progressRefreshIntervalMillis = millis;
            return this;
        }

        @NonNull
        public NetworkClientConfig build() {
            return new NetworkClientConfig(this);
        }
    }
}
