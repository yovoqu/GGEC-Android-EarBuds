package com.yovo.biz_agent.model.workflow;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;
import java.util.function.Predicate;

/** 节点级超时与指数退避重试策略（支持自定义可重试异常谓词与 ±25% 抖动退避）。 */
public record NodeRetryPolicy(
        int maxAttempts,
        long initialBackoffMs,
        double multiplier,
        long nodeTimeoutMs,
        @Nullable Predicate<Throwable> retryablePredicate) {

    /**
     * 默认可重试异常谓词：跳过确定性编程/安全错误（{@link IllegalArgumentException}、
     * {@link NullPointerException}、{@link SecurityException}、{@link UnsupportedOperationException}），
     * 允许瞬态 I/O、超时与运行时状态异常按指数退避策略重试。
     */
    public static final Predicate<Throwable> DEFAULT_RETRYABLE_PREDICATE = throwable ->
            !(throwable instanceof IllegalArgumentException
                    || throwable instanceof NullPointerException
                    || throwable instanceof SecurityException
                    || throwable instanceof UnsupportedOperationException);

    public static final NodeRetryPolicy NO_RETRY =
            new NodeRetryPolicy(1, 0L, 1.0, 30_000L, DEFAULT_RETRYABLE_PREDICATE);
    public static final NodeRetryPolicy DEFAULT =
            new NodeRetryPolicy(1, 500L, 2.0, 30_000L, DEFAULT_RETRYABLE_PREDICATE);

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
        if (retryablePredicate == null) {
            retryablePredicate = DEFAULT_RETRYABLE_PREDICATE;
        }
    }

    public NodeRetryPolicy(
            int maxAttempts,
            long initialBackoffMs,
            double multiplier,
            long nodeTimeoutMs) {
        this(maxAttempts, initialBackoffMs, multiplier, nodeTimeoutMs, DEFAULT_RETRYABLE_PREDICATE);
    }

    @NonNull
    public static NodeRetryPolicy of(
            int maxAttempts,
            long initialBackoffMs,
            double multiplier,
            long nodeTimeoutMs) {
        return new NodeRetryPolicy(
                maxAttempts, initialBackoffMs, multiplier, nodeTimeoutMs, DEFAULT_RETRYABLE_PREDICATE);
    }

    @NonNull
    public static NodeRetryPolicy of(
            int maxAttempts,
            long initialBackoffMs,
            double multiplier,
            long nodeTimeoutMs,
            @Nullable Predicate<Throwable> retryablePredicate) {
        return new NodeRetryPolicy(
                maxAttempts, initialBackoffMs, multiplier, nodeTimeoutMs, retryablePredicate);
    }

    /** 判定给定异常是否允许按策略进行重试。 */
    public boolean isRetryable(@NonNull Throwable cause) {
        Objects.requireNonNull(cause, "cause");
        Predicate<Throwable> predicate = retryablePredicate != null
                ? retryablePredicate
                : DEFAULT_RETRYABLE_PREDICATE;
        return predicate.test(cause);
    }

    /**
     * 计算第 {@code failedAttempt} 次失败后的基准退避等待毫秒数（1-based，不含抖动）。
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

    /**
     * 计算第 {@code failedAttempt} 次失败后的 ±25% 抖动退避等待毫秒数（1-based）。
     *
     * @param jitterSample {@code [0.0, 1.0]} 区间的随机样本（0.0 对应 -25%，0.5 对应无偏移，1.0 对应 +25%）
     */
    public long computeJitteredBackoffMs(int failedAttempt, double jitterSample) {
        long base = computeBackoffMs(failedAttempt);
        if (base <= 0L) {
            return 0L;
        }
        double clamped = Math.max(0.0, Math.min(1.0, jitterSample));
        double factor = 0.75 + (clamped * 0.50);
        long jittered = Math.round(base * factor);
        return Math.max(0L, Math.min(MAX_BACKOFF_MS, jittered));
    }
}
