package com.yovo.lib_common.network.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;

/**
 * 不可变请求重试策略。
 * 默认重试 408/429/5xx 与非超时 IO 异常，遵守 Retry-After / retry-after-ms 响应头。
 */
public final class NetworkRetryPolicy {

    private static final Set<Integer> DEFAULT_RETRY_STATUS_CODES;

    static {
        Set<Integer> codes = new LinkedHashSet<>();
        codes.add(408);
        codes.add(429);
        for (int code = 500; code <= 599; code++) {
            codes.add(code);
        }
        DEFAULT_RETRY_STATUS_CODES = Collections.unmodifiableSet(codes);
    }

    private static final NetworkRetryPolicy NONE = new Builder().maxRetries(0).build();
    private static final NetworkRetryPolicy DEFAULTS = new Builder().build();

    private final int maxRetries;
    private final long initialDelayMillis;
    private final long maxDelayMillis;
    private final double backoffMultiplier;
    private final double jitterRatio;
    private final Set<Integer> retryStatusCodes;
    private final boolean respectRetryAfterHeader;
    private final boolean retryOnIoException;
    private final boolean retryOnTimeout;

    private NetworkRetryPolicy(Builder builder) {
        this.maxRetries = builder.maxRetries;
        this.initialDelayMillis = builder.initialDelayMillis;
        this.maxDelayMillis = builder.maxDelayMillis;
        this.backoffMultiplier = builder.backoffMultiplier;
        this.jitterRatio = builder.jitterRatio;
        this.retryStatusCodes = Collections.unmodifiableSet(new LinkedHashSet<>(builder.retryStatusCodes));
        this.respectRetryAfterHeader = builder.respectRetryAfterHeader;
        this.retryOnIoException = builder.retryOnIoException;
        this.retryOnTimeout = builder.retryOnTimeout;
    }

    @NonNull
    public static NetworkRetryPolicy none() {
        return NONE;
    }

    @NonNull
    public static NetworkRetryPolicy defaults() {
        return DEFAULTS;
    }

    @NonNull
    public static Builder builder() {
        return new Builder();
    }

    public int maxRetries() {
        return maxRetries;
    }

    public long initialDelayMillis() {
        return initialDelayMillis;
    }

    public long maxDelayMillis() {
        return maxDelayMillis;
    }

    public double backoffMultiplier() {
        return backoffMultiplier;
    }

    public double jitterRatio() {
        return jitterRatio;
    }

    @NonNull
    public Set<Integer> retryStatusCodes() {
        return retryStatusCodes;
    }

    public boolean shouldRetryStatus(int statusCode) {
        return retryStatusCodes.contains(statusCode);
    }

    public boolean respectRetryAfterHeader() {
        return respectRetryAfterHeader;
    }

    public boolean retryOnIoException() {
        return retryOnIoException;
    }

    public boolean retryOnTimeout() {
        return retryOnTimeout;
    }

    public static final class Builder {
        private int maxRetries = 2;
        private long initialDelayMillis = 200L;
        private long maxDelayMillis = 5_000L;
        private double backoffMultiplier = 2.0;
        private double jitterRatio = 0.0;
        private Set<Integer> retryStatusCodes = new LinkedHashSet<>(DEFAULT_RETRY_STATUS_CODES);
        private boolean respectRetryAfterHeader = true;
        private boolean retryOnIoException = true;
        private boolean retryOnTimeout = true;

        @NonNull
        public Builder maxRetries(int maxRetries) {
            if (maxRetries < 0) {
                throw new IllegalArgumentException("maxRetries must be >= 0");
            }
            this.maxRetries = maxRetries;
            return this;
        }

        @NonNull
        public Builder initialDelayMillis(long initialDelayMillis) {
            if (initialDelayMillis < 0) {
                throw new IllegalArgumentException("initialDelayMillis must be >= 0");
            }
            this.initialDelayMillis = initialDelayMillis;
            return this;
        }

        @NonNull
        public Builder maxDelayMillis(long maxDelayMillis) {
            if (maxDelayMillis < 0) {
                throw new IllegalArgumentException("maxDelayMillis must be >= 0");
            }
            this.maxDelayMillis = maxDelayMillis;
            return this;
        }

        @NonNull
        public Builder backoffMultiplier(double backoffMultiplier) {
            if (backoffMultiplier < 1.0) {
                throw new IllegalArgumentException("backoffMultiplier must be >= 1.0");
            }
            this.backoffMultiplier = backoffMultiplier;
            return this;
        }

        @NonNull
        public Builder jitterRatio(double jitterRatio) {
            if (jitterRatio < 0.0 || jitterRatio > 1.0) {
                throw new IllegalArgumentException("jitterRatio must be within [0.0, 1.0]");
            }
            this.jitterRatio = jitterRatio;
            return this;
        }

        @NonNull
        public Builder retryStatusCodes(@Nullable Set<Integer> retryStatusCodes) {
            this.retryStatusCodes = retryStatusCodes == null
                    ? new LinkedHashSet<>()
                    : new LinkedHashSet<>(retryStatusCodes);
            return this;
        }

        @NonNull
        public Builder respectRetryAfterHeader(boolean respectRetryAfterHeader) {
            this.respectRetryAfterHeader = respectRetryAfterHeader;
            return this;
        }

        @NonNull
        public Builder retryOnIoException(boolean retryOnIoException) {
            this.retryOnIoException = retryOnIoException;
            return this;
        }

        @NonNull
        public Builder retryOnTimeout(boolean retryOnTimeout) {
            this.retryOnTimeout = retryOnTimeout;
            return this;
        }

        @NonNull
        public NetworkRetryPolicy build() {
            return new NetworkRetryPolicy(this);
        }
    }
}
