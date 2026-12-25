package com.yovo.biz_agent.internal.kernel.model;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.model.model.ModelRef;

import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 端点熔断器（CLOSED -> OPEN -> HALF_OPEN）：
 * 连续出现 429/5xx/超时达到阈值后自动冷却，避免雪崩重试并触发 ModelRouter 降级。
 */
public final class EndpointCircuitBreaker {

    private static final int DEFAULT_FAILURE_THRESHOLD = 3;
    private static final long DEFAULT_COOLDOWN_MS = 30_000L;

    private static final class Entry {
        int consecutiveFailures;
        long openUntilMs;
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
        Entry entry = states.get(ref.key());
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

    public void recordSuccess(@NonNull ModelRef ref) {
        Entry entry = states.get(ref.key());
        if (entry != null) {
            synchronized (entry) {
                entry.consecutiveFailures = 0;
                entry.openUntilMs = 0L;
            }
        }
    }

    public void recordFailure(@NonNull ModelRef ref) {
        Entry entry = states.computeIfAbsent(ref.key(), k -> new Entry());
        synchronized (entry) {
            entry.consecutiveFailures++;
            if (entry.consecutiveFailures >= failureThreshold) {
                entry.openUntilMs = clock.nowMs() + cooldownMs;
            }
        }
    }

    public void reset(@NonNull ModelRef ref) {
        states.remove(ref.key());
    }
}
