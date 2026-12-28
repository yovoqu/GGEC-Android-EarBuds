package com.yovo.biz_agent.internal.kernel.tool;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.internal.port.AgentClock;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 每工具独立令牌桶限流器（基于 {@link AgentClock}，线程安全，零 {@code Thread.sleep} 阻塞）。
 */
public final class ToolRateLimiter {

    public static final int DEFAULT_CAPACITY = 20;
    public static final double DEFAULT_REFILL_TOKENS_PER_SECOND = 10.0d;

    private record Quota(double capacity, double refillPerMs) {
    }

    private static final class Bucket {
        double capacity;
        double refillPerMs;
        double tokens;
        long lastRefillMs;

        Bucket(double capacity, double refillPerMs, long nowMs) {
            this.capacity = capacity;
            this.refillPerMs = refillPerMs;
            this.tokens = capacity;
            this.lastRefillMs = nowMs;
        }
    }

    private final AgentClock clock;
    private final Quota defaultQuota;
    private final Map<String, Quota> customQuotas = new ConcurrentHashMap<>();
    private final Map<String, Bucket> buckets = new ConcurrentHashMap<>();

    public ToolRateLimiter(@NonNull AgentClock clock) {
        this(clock, DEFAULT_CAPACITY, DEFAULT_REFILL_TOKENS_PER_SECOND);
    }

    public ToolRateLimiter(@NonNull AgentClock clock, int defaultCapacity, double defaultRefillTokensPerSecond) {
        this.clock = Objects.requireNonNull(clock, "clock");
        if (defaultCapacity < 1) {
            throw new IllegalArgumentException("defaultCapacity must be >= 1");
        }
        if (defaultRefillTokensPerSecond <= 0.0d || !Double.isFinite(defaultRefillTokensPerSecond)) {
            throw new IllegalArgumentException("defaultRefillTokensPerSecond must be finite and > 0");
        }
        this.defaultQuota = new Quota(defaultCapacity, defaultRefillTokensPerSecond / 1_000.0d);
    }

    /**
     * 为指定工具配置独立令牌桶配额（覆盖默认配额并平滑调整当前桶上限）。
     */
    public void configureTool(@NonNull String toolName, int capacity, double refillTokensPerSecond) {
        Objects.requireNonNull(toolName, "toolName");
        if (capacity < 1) {
            throw new IllegalArgumentException("capacity must be >= 1");
        }
        if (refillTokensPerSecond <= 0.0d || !Double.isFinite(refillTokensPerSecond)) {
            throw new IllegalArgumentException("refillTokensPerSecond must be finite and > 0");
        }
        Quota quota = new Quota(capacity, refillTokensPerSecond / 1_000.0d);
        customQuotas.put(toolName, quota);
        Bucket bucket = buckets.get(toolName);
        if (bucket != null) {
            long now = clock.nowMs();
            synchronized (bucket) {
                refillLocked(bucket, now);
                bucket.capacity = quota.capacity();
                bucket.refillPerMs = quota.refillPerMs();
                bucket.tokens = Math.min(bucket.tokens, bucket.capacity);
            }
        }
    }

    /**
     * 非阻塞尝试消耗 1 枚令牌。
     */
    public boolean tryAcquire(@NonNull String toolName) {
        return tryAcquire(toolName, 1);
    }

    /**
     * 非阻塞尝试消耗指定数量令牌。
     */
    public boolean tryAcquire(@NonNull String toolName, int permits) {
        Objects.requireNonNull(toolName, "toolName");
        if (permits <= 0) {
            throw new IllegalArgumentException("permits must be > 0");
        }
        long now = clock.nowMs();
        Bucket bucket = getOrCreateBucket(toolName, now);
        synchronized (bucket) {
            refillLocked(bucket, now);
            if (bucket.tokens + 1e-9d >= permits) {
                bucket.tokens = Math.max(0.0d, bucket.tokens - permits);
                return true;
            }
            return false;
        }
    }

    /**
     * 估算距离下一次可消耗 1 枚令牌还需等待的毫秒数（若已有可用令牌则返回 0）。
     */
    public long retryAfterMs(@NonNull String toolName) {
        Objects.requireNonNull(toolName, "toolName");
        long now = clock.nowMs();
        Bucket bucket = buckets.get(toolName);
        if (bucket == null) {
            return 0L;
        }
        synchronized (bucket) {
            refillLocked(bucket, now);
            if (bucket.tokens >= 1.0d) {
                return 0L;
            }
            double deficit = 1.0d - bucket.tokens;
            return Math.max(1L, (long) Math.ceil(deficit / bucket.refillPerMs));
        }
    }

    public double availableTokens(@NonNull String toolName) {
        Objects.requireNonNull(toolName, "toolName");
        long now = clock.nowMs();
        Bucket bucket = buckets.get(toolName);
        if (bucket == null) {
            return quotaFor(toolName).capacity();
        }
        synchronized (bucket) {
            refillLocked(bucket, now);
            return bucket.tokens;
        }
    }

    public void reset(@NonNull String toolName) {
        buckets.remove(Objects.requireNonNull(toolName, "toolName"));
    }

    public void resetAll() {
        buckets.clear();
    }

    @NonNull
    private Bucket getOrCreateBucket(@NonNull String toolName, long now) {
        return buckets.computeIfAbsent(toolName, key -> {
            Quota q = quotaFor(key);
            return new Bucket(q.capacity(), q.refillPerMs(), now);
        });
    }

    @NonNull
    private Quota quotaFor(@NonNull String toolName) {
        Quota custom = customQuotas.get(toolName);
        return custom != null ? custom : defaultQuota;
    }

    private static void refillLocked(@NonNull Bucket bucket, long nowMs) {
        long elapsed = nowMs - bucket.lastRefillMs;
        if (elapsed > 0L) {
            bucket.tokens = Math.min(bucket.capacity, bucket.tokens + elapsed * bucket.refillPerMs);
            bucket.lastRefillMs = nowMs;
        } else if (nowMs < bucket.lastRefillMs) {
            // 时钟回拨保护
            bucket.lastRefillMs = nowMs;
        }
    }
}
