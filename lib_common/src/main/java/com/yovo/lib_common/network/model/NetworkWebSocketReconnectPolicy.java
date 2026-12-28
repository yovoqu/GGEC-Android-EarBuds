package com.yovo.lib_common.network.model;

import androidx.annotation.NonNull;

/**
 * 不可变 WebSocket 自动重连策略（默认禁用）。
 */
public final class NetworkWebSocketReconnectPolicy {

    private static final NetworkWebSocketReconnectPolicy DISABLED =
            new Builder().maxReconnectAttempts(0).build();

    private final int maxReconnectAttempts;
    private final long initialDelayMillis;
    private final long maxDelayMillis;
    private final double backoffMultiplier;

    private NetworkWebSocketReconnectPolicy(Builder builder) {
        this.maxReconnectAttempts = builder.maxReconnectAttempts;
        this.initialDelayMillis = builder.initialDelayMillis;
        this.maxDelayMillis = builder.maxDelayMillis;
        this.backoffMultiplier = builder.backoffMultiplier;
    }

    @NonNull
    public static NetworkWebSocketReconnectPolicy disabled() {
        return DISABLED;
    }

    @NonNull
    public static Builder builder() {
        return new Builder();
    }

    public boolean isEnabled() {
        return maxReconnectAttempts > 0;
    }

    public int maxReconnectAttempts() {
        return maxReconnectAttempts;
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

    public long delayForAttempt(int attemptIndex) {
        double raw = initialDelayMillis * Math.pow(backoffMultiplier, Math.min(Math.max(0, attemptIndex), 30));
        long delay = Double.isInfinite(raw) || raw >= Long.MAX_VALUE ? maxDelayMillis : (long) raw;
        return Math.min(Math.max(0L, delay), maxDelayMillis);
    }

    public static final class Builder {
        private int maxReconnectAttempts;
        private long initialDelayMillis = 500L;
        private long maxDelayMillis = 30_000L;
        private double backoffMultiplier = 2.0;

        @NonNull
        public Builder maxReconnectAttempts(int maxReconnectAttempts) {
            if (maxReconnectAttempts < 0) {
                throw new IllegalArgumentException("maxReconnectAttempts must be >= 0");
            }
            this.maxReconnectAttempts = maxReconnectAttempts;
            return this;
        }

        @NonNull
        public Builder initialDelayMillis(long initialDelayMillis) {
            if (initialDelayMillis < 0L) {
                throw new IllegalArgumentException("initialDelayMillis must be >= 0");
            }
            this.initialDelayMillis = initialDelayMillis;
            return this;
        }

        @NonNull
        public Builder maxDelayMillis(long maxDelayMillis) {
            if (maxDelayMillis < 0L) {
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
        public NetworkWebSocketReconnectPolicy build() {
            return new NetworkWebSocketReconnectPolicy(this);
        }
    }
}
