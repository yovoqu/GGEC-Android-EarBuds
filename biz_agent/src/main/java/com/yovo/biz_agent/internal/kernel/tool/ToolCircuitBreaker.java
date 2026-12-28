package com.yovo.biz_agent.internal.kernel.tool;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.model.tool.ToolCircuitState;
import com.yovo.biz_agent.model.tool.ToolHealthSnapshot;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 每工具独立熔断器 FSM（{@code CLOSED <-> OPEN <-> HALF_OPEN}）：
 * <ul>
 *   <li>60s 滑动窗口统计失败率，满足「连续失败 >= 3 次」或「窗口内样本 >= 5 且失败率 >= 60%」立即跳闸；</li>
 *   <li>冷却期默认 30s 起步，若 {@code HALF_OPEN} 探测再次失败则指数翻倍（30s -> 60s -> 120s -> 240s -> 300s 上限）；</li>
 *   <li>{@code HALF_OPEN} 期间严格仅放行单次探测调用，避免惊群效应。</li>
 * </ul>
 */
public final class ToolCircuitBreaker {

    public static final long DEFAULT_WINDOW_MS = 60_000L;
    public static final int DEFAULT_CONSECUTIVE_FAILURE_THRESHOLD = 3;
    public static final double DEFAULT_FAILURE_RATE_THRESHOLD = 0.60d;
    public static final int DEFAULT_MIN_WINDOW_SAMPLES = 5;
    public static final long DEFAULT_BASE_COOLDOWN_MS = 30_000L;
    public static final long DEFAULT_MAX_COOLDOWN_MS = 300_000L;

    private record WindowSample(long timestampMs, boolean success) {
    }

    private static final class Entry {
        ToolCircuitState state = ToolCircuitState.CLOSED;
        int consecutiveFailures;
        int consecutiveOpens;
        long openUntilMs;
        boolean probeInFlight;
        long totalCalls;
        long totalFailures;
        final Deque<WindowSample> window = new ArrayDeque<>();
        int windowFailures;
    }

    private final AgentClock clock;
    private final long windowMs;
    private final int consecutiveFailureThreshold;
    private final double failureRateThreshold;
    private final int minWindowSamples;
    private final long baseCooldownMs;
    private final long maxCooldownMs;
    private final Map<String, Entry> entries = new ConcurrentHashMap<>();

    public ToolCircuitBreaker(@NonNull AgentClock clock) {
        this(
                clock,
                DEFAULT_WINDOW_MS,
                DEFAULT_CONSECUTIVE_FAILURE_THRESHOLD,
                DEFAULT_FAILURE_RATE_THRESHOLD,
                DEFAULT_MIN_WINDOW_SAMPLES,
                DEFAULT_BASE_COOLDOWN_MS,
                DEFAULT_MAX_COOLDOWN_MS);
    }

    public ToolCircuitBreaker(
            @NonNull AgentClock clock,
            long windowMs,
            int consecutiveFailureThreshold,
            double failureRateThreshold,
            int minWindowSamples,
            long baseCooldownMs,
            long maxCooldownMs) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.windowMs = Math.max(1_000L, windowMs);
        this.consecutiveFailureThreshold = Math.max(1, consecutiveFailureThreshold);
        this.failureRateThreshold = Math.max(0.01d, Math.min(1.0d, failureRateThreshold));
        this.minWindowSamples = Math.max(1, minWindowSamples);
        this.baseCooldownMs = Math.max(1_000L, baseCooldownMs);
        this.maxCooldownMs = Math.max(this.baseCooldownMs, maxCooldownMs);
    }

    /**
     * 非消费检查：当前工具是否处于阻断态（冷却未到期的 {@code OPEN} 或已有探测在途的 {@code HALF_OPEN}）。
     */
    public boolean isBlocked(@NonNull String toolName) {
        Entry entry = entries.get(Objects.requireNonNull(toolName, "toolName"));
        if (entry == null) {
            return false;
        }
        long now = clock.nowMs();
        synchronized (entry) {
            refreshStateLocked(entry, now);
            if (entry.state == ToolCircuitState.OPEN) {
                return true;
            }
            return entry.state == ToolCircuitState.HALF_OPEN && entry.probeInFlight;
        }
    }

    /**
     * 尝试获取一次执行许可：{@code CLOSED} 正常放行，{@code HALF_OPEN} 仅放行单个探测请求，{@code OPEN} 拒绝。
     */
    public boolean tryAcquire(@NonNull String toolName) {
        Entry entry = entries.computeIfAbsent(Objects.requireNonNull(toolName, "toolName"), k -> new Entry());
        long now = clock.nowMs();
        synchronized (entry) {
            refreshStateLocked(entry, now);
            if (entry.state == ToolCircuitState.CLOSED) {
                return true;
            }
            if (entry.state == ToolCircuitState.HALF_OPEN && !entry.probeInFlight) {
                entry.probeInFlight = true;
                return true;
            }
            return false;
        }
    }

    /**
     * 若探测请求在未产出执行结果前被取消，释放 {@code HALF_OPEN} 探测占位。
     */
    public void releaseProbeIfCancelled(@NonNull String toolName) {
        Entry entry = entries.get(Objects.requireNonNull(toolName, "toolName"));
        if (entry == null) {
            return;
        }
        synchronized (entry) {
            if (entry.state == ToolCircuitState.HALF_OPEN && entry.probeInFlight) {
                entry.probeInFlight = false;
            }
        }
    }

    /**
     * 记录一次工具执行成功（若处于 {@code HALF_OPEN} 则恢复至 {@code CLOSED} 并重置退避阶梯）。
     */
    public void recordSuccess(@NonNull String toolName) {
        Entry entry = entries.computeIfAbsent(Objects.requireNonNull(toolName, "toolName"), k -> new Entry());
        long now = clock.nowMs();
        synchronized (entry) {
            entry.totalCalls++;
            if (entry.state == ToolCircuitState.HALF_OPEN || entry.state == ToolCircuitState.OPEN) {
                entry.state = ToolCircuitState.CLOSED;
                entry.probeInFlight = false;
                entry.consecutiveFailures = 0;
                entry.consecutiveOpens = 0;
                entry.openUntilMs = 0L;
                entry.window.clear();
                entry.windowFailures = 0;
            } else {
                entry.consecutiveFailures = 0;
                evictExpiredLocked(entry, now);
            }
            entry.window.addLast(new WindowSample(now, true));
        }
    }

    /**
     * 记录一次工具执行失败（满足连续失败或滑动窗口失败率阈值即跳闸，{@code HALF_OPEN} 失败则冷却翻倍）。
     */
    public void recordFailure(@NonNull String toolName) {
        Entry entry = entries.computeIfAbsent(Objects.requireNonNull(toolName, "toolName"), k -> new Entry());
        long now = clock.nowMs();
        synchronized (entry) {
            entry.totalCalls++;
            entry.totalFailures++;
            entry.consecutiveFailures++;
            evictExpiredLocked(entry, now);
            entry.window.addLast(new WindowSample(now, false));
            entry.windowFailures++;

            if (entry.state == ToolCircuitState.HALF_OPEN) {
                entry.probeInFlight = false;
                tripOpenLocked(entry, now, entry.consecutiveOpens + 1);
                return;
            }
            if (entry.state == ToolCircuitState.CLOSED) {
                boolean consecutiveTripped = entry.consecutiveFailures >= consecutiveFailureThreshold;
                int samples = entry.window.size();
                boolean rateTripped = samples >= minWindowSamples
                        && ((double) entry.windowFailures / (double) samples) >= failureRateThreshold;
                if (consecutiveTripped || rateTripped) {
                    tripOpenLocked(entry, now, 1);
                }
            }
        }
    }

    @NonNull
    public ToolCircuitState getState(@NonNull String toolName) {
        Entry entry = entries.get(Objects.requireNonNull(toolName, "toolName"));
        if (entry == null) {
            return ToolCircuitState.CLOSED;
        }
        long now = clock.nowMs();
        synchronized (entry) {
            refreshStateLocked(entry, now);
            return entry.state;
        }
    }

    public long remainingCooldownMs(@NonNull String toolName) {
        Entry entry = entries.get(Objects.requireNonNull(toolName, "toolName"));
        if (entry == null) {
            return 0L;
        }
        long now = clock.nowMs();
        synchronized (entry) {
            refreshStateLocked(entry, now);
            if (entry.state != ToolCircuitState.OPEN) {
                return 0L;
            }
            return Math.max(0L, entry.openUntilMs - now);
        }
    }

    @NonNull
    public ToolHealthSnapshot snapshot(@NonNull String toolName) {
        Objects.requireNonNull(toolName, "toolName");
        Entry entry = entries.get(toolName);
        if (entry == null) {
            return new ToolHealthSnapshot(toolName, ToolCircuitState.CLOSED, 0, 0L, 0L, 0L);
        }
        long now = clock.nowMs();
        synchronized (entry) {
            refreshStateLocked(entry, now);
            return new ToolHealthSnapshot(
                    toolName,
                    entry.state,
                    entry.consecutiveFailures,
                    entry.state == ToolCircuitState.OPEN ? entry.openUntilMs : 0L,
                    entry.totalCalls,
                    entry.totalFailures);
        }
    }

    @NonNull
    public List<ToolHealthSnapshot> snapshots() {
        List<ToolHealthSnapshot> out = new ArrayList<>(entries.size());
        long now = clock.nowMs();
        for (Map.Entry<String, Entry> pair : entries.entrySet()) {
            Entry entry = pair.getValue();
            synchronized (entry) {
                refreshStateLocked(entry, now);
                out.add(new ToolHealthSnapshot(
                        pair.getKey(),
                        entry.state,
                        entry.consecutiveFailures,
                        entry.state == ToolCircuitState.OPEN ? entry.openUntilMs : 0L,
                        entry.totalCalls,
                        entry.totalFailures));
            }
        }
        out.sort(Comparator.comparing(ToolHealthSnapshot::toolName));
        return List.copyOf(out);
    }

    public void reset(@NonNull String toolName) {
        entries.remove(Objects.requireNonNull(toolName, "toolName"));
    }

    public void resetAll() {
        entries.clear();
    }

    private void refreshStateLocked(@NonNull Entry entry, long now) {
        if (entry.state == ToolCircuitState.OPEN && now >= entry.openUntilMs) {
            entry.state = ToolCircuitState.HALF_OPEN;
            entry.probeInFlight = false;
        }
    }

    private void tripOpenLocked(@NonNull Entry entry, long now, int openCount) {
        entry.state = ToolCircuitState.OPEN;
        entry.consecutiveOpens = Math.max(1, openCount);
        int shift = Math.min(entry.consecutiveOpens - 1, 10);
        long multiplier = 1L << shift;
        long cooldown = baseCooldownMs > maxCooldownMs / multiplier
                ? maxCooldownMs
                : Math.min(maxCooldownMs, baseCooldownMs * multiplier);
        entry.openUntilMs = now + cooldown;
    }

    private void evictExpiredLocked(@NonNull Entry entry, long now) {
        long cutoff = now - windowMs;
        while (!entry.window.isEmpty()) {
            WindowSample oldest = entry.window.peekFirst();
            if (oldest.timestampMs() < cutoff) {
                entry.window.removeFirst();
                if (!oldest.success()) {
                    entry.windowFailures = Math.max(0, entry.windowFailures - 1);
                }
            } else {
                break;
            }
        }
    }
}
