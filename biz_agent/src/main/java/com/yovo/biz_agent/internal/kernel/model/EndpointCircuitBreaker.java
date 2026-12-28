package com.yovo.biz_agent.internal.kernel.model;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.model.model.ModelRef;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 端点熔断器与限流冷却控制器：
 * <ul>
 *   <li>5xx / 传输故障走三态熔断（CLOSED -> OPEN -> HALF_OPEN），达到连续失败阈值后触发熔断冷却；</li>
 *   <li>HTTP 429 走独立 {@code Retry-After} 限流冷却截止时间（默认无头冷却 15s），不误触发 5xx 故障计数；</li>
 *   <li>支持按 {@link ModelRef} 或 {@code endpointKey} 精确查询剩余冷却时间，支撑首字前自动 Failover。</li>
 * </ul>
 */
public final class EndpointCircuitBreaker {

    public static final int DEFAULT_FAILURE_THRESHOLD = 3;
    public static final long DEFAULT_COOLDOWN_MS = 30_000L;
    public static final long DEFAULT_RATE_LIMIT_COOLDOWN_MS = 15_000L;

    private static final class Entry {
        int consecutiveFailures;
        long openUntilMs;
        long rateLimitUntilMs;
    }

    private final AgentClock clock;
    private final int failureThreshold;
    private final long cooldownMs;
    private final Map<String, Entry> states = new ConcurrentHashMap<>();

    public EndpointCircuitBreaker(@NonNull AgentClock clock) {
        this(clock, DEFAULT_FAILURE_THRESHOLD, DEFAULT_COOLDOWN_MS);
    }

    public EndpointCircuitBreaker(@NonNull AgentClock clock, int failureThreshold, long cooldownMs) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.failureThreshold = Math.max(1, failureThreshold);
        this.cooldownMs = Math.max(1_000L, cooldownMs);
    }

    public boolean isOpen(@NonNull ModelRef ref) {
        return isOpen(Objects.requireNonNull(ref, "ref").key());
    }

    public boolean isOpen(@NonNull String endpointKey) {
        Entry entry = states.get(Objects.requireNonNull(endpointKey, "endpointKey"));
        if (entry == null) {
            return false;
        }
        synchronized (entry) {
            if (entry.openUntilMs <= 0L) {
                return false;
            }
            if (clock.nowMs() >= entry.openUntilMs) {
                // HALF_OPEN：允许下一次试探
                entry.openUntilMs = 0L;
                entry.consecutiveFailures = Math.max(0, failureThreshold - 1);
                return false;
            }
            return true;
        }
    }

    public boolean isRateLimited(@NonNull ModelRef ref) {
        return isRateLimited(Objects.requireNonNull(ref, "ref").key());
    }

    public boolean isRateLimited(@NonNull String endpointKey) {
        Entry entry = states.get(Objects.requireNonNull(endpointKey, "endpointKey"));
        if (entry == null) {
            return false;
        }
        synchronized (entry) {
            if (entry.rateLimitUntilMs <= 0L) {
                return false;
            }
            if (clock.nowMs() >= entry.rateLimitUntilMs) {
                entry.rateLimitUntilMs = 0L;
                return false;
            }
            return true;
        }
    }

    /** 若端点处于 5xx 熔断打开或 429 限流冷却中则返回 {@code true}。 */
    public boolean isUnavailable(@NonNull ModelRef ref) {
        return isUnavailable(Objects.requireNonNull(ref, "ref").key());
    }

    /** 若端点处于 5xx 熔断打开或 429 限流冷却中则返回 {@code true}。 */
    public boolean isUnavailable(@NonNull String endpointKey) {
        Objects.requireNonNull(endpointKey, "endpointKey");
        return isOpen(endpointKey) || isRateLimited(endpointKey);
    }

    /** 记录 HTTP 429 限流冷却（{@code retryAfterMs <= 0} 时默认冷却 15s），与 5xx 故障熔断严格分离。 */
    public void recordRateLimit(@NonNull String endpointKey, long retryAfterMs) {
        Objects.requireNonNull(endpointKey, "endpointKey");
        long effectiveDelay = retryAfterMs > 0L ? retryAfterMs : DEFAULT_RATE_LIMIT_COOLDOWN_MS;
        long deadline = clock.nowMs() + effectiveDelay;
        Entry entry = states.computeIfAbsent(endpointKey, k -> new Entry());
        synchronized (entry) {
            if (deadline > entry.rateLimitUntilMs) {
                entry.rateLimitUntilMs = deadline;
            }
        }
    }

    public void recordRateLimit(@NonNull ModelRef ref, long retryAfterMs) {
        recordRateLimit(Objects.requireNonNull(ref, "ref").key(), retryAfterMs);
    }

    /** 返回该端点剩余的不可用冷却时长（综合 429 冷却与 5xx 熔断冷却，已恢复返回 0）。 */
    public long remainingCooldownMs(@NonNull String endpointKey) {
        Entry entry = states.get(Objects.requireNonNull(endpointKey, "endpointKey"));
        if (entry == null) {
            return 0L;
        }
        long now = clock.nowMs();
        synchronized (entry) {
            long openRem = entry.openUntilMs > now ? entry.openUntilMs - now : 0L;
            if (openRem == 0L && entry.openUntilMs > 0L) {
                entry.openUntilMs = 0L;
                entry.consecutiveFailures = Math.max(0, failureThreshold - 1);
            }
            long rateRem = entry.rateLimitUntilMs > now ? entry.rateLimitUntilMs - now : 0L;
            if (rateRem == 0L && entry.rateLimitUntilMs > 0L) {
                entry.rateLimitUntilMs = 0L;
            }
            return Math.max(openRem, rateRem);
        }
    }

    public long remainingCooldownMs(@NonNull ModelRef ref) {
        return remainingCooldownMs(Objects.requireNonNull(ref, "ref").key());
    }

    public void recordSuccess(@NonNull ModelRef ref) {
        recordSuccess(Objects.requireNonNull(ref, "ref").key());
    }

    public void recordSuccess(@NonNull String endpointKey) {
        Entry entry = states.get(Objects.requireNonNull(endpointKey, "endpointKey"));
        if (entry != null) {
            synchronized (entry) {
                entry.consecutiveFailures = 0;
                entry.openUntilMs = 0L;
                entry.rateLimitUntilMs = 0L;
            }
        }
    }

    public void recordFailure(@NonNull ModelRef ref) {
        recordFailure(Objects.requireNonNull(ref, "ref").key());
    }

    public void recordFailure(@NonNull String endpointKey) {
        Entry entry = states.computeIfAbsent(Objects.requireNonNull(endpointKey, "endpointKey"), k -> new Entry());
        synchronized (entry) {
            entry.consecutiveFailures++;
            if (entry.consecutiveFailures >= failureThreshold) {
                entry.openUntilMs = clock.nowMs() + cooldownMs;
            }
        }
    }

    public void reset(@NonNull ModelRef ref) {
        reset(Objects.requireNonNull(ref, "ref").key());
    }

    public void reset(@NonNull String endpointKey) {
        states.remove(Objects.requireNonNull(endpointKey, "endpointKey"));
    }
}
