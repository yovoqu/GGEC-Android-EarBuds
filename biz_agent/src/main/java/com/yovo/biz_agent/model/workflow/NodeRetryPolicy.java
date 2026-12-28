package com.yovo.biz_agent.model.workflow;

import androidx.annotation.NonNull;

/** 节点级超时与指数退避重试策略。 */
public record NodeRetryPolicy(
        int maxAttempts,
        long initialBackoffMs,
        double multiplier,
        long nodeTimeoutMs) {

    public static final NodeRetryPolicy NO_RETRY = new NodeRetryPolicy(1, 0L, 1.0, 30_000L);
    public static final NodeRetryPolicy DEFAULT = new NodeRetryPolicy(1, 500L, 2.0, 30_000L);

    private static final long MAX_BACKOFF_MS = 600_000L;

    public NodeRetryPolicy {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("maxAttempts must be >= 1, got " + maxAttempts);
        }
        if (initialBackoffMs < 0L) {
            throw new IllegalArgumentException("initialBackoffMs must be >= 0, got " + initialBackoffMs);
        }
        if (Double.isNaN(multiplier) || Double.isInfinite(multiplier) || multiplier < 1.0) {
            throw new IllegalArgumentException("multiplier must be finite and >= 1.0, got " + multiplier);
        }
        if (nodeTimeoutMs <= 0L) {
            throw new IllegalArgumentException("nodeTimeoutMs must be > 0, got " + nodeTimeoutMs);
        }
    }

    @NonNull
    public static NodeRetryPolicy of(
            int maxAttempts,
            long initialBackoffMs,
            double multiplier,
            long nodeTimeoutMs) {
        return new NodeRetryPolicy(maxAttempts, initialBackoffMs, multiplier, nodeTimeoutMs);
    }

    /**
     * 计算第 {@code failedAttempt} 次失败后的退避等待毫秒数（1-based）。
     */
    public long computeBackoffMs(int failedAttempt) {
        if (failedAttempt < 1 || initialBackoffMs == 0L) {
            return 0L;
        }
        double scaled = initialBackoffMs * Math.pow(multiplier, failedAttempt - 1);
        if (Double.isNaN(scaled) || Double.isInfinite(scaled) || scaled >= MAX_BACKOFF_MS) {
            return MAX_BACKOFF_MS;
        }
        return Math.max(0L, Math.round(scaled));
    }
}
