package com.yovo.biz_agent.internal.kernel.wakeup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.model.wakeup.ProactivityPolicy;

import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Objects;

/**
 * 独立主动性决策引擎（ProactivityEngine）：
 * 在持续陪伴流与后台例程触发时，按「全局开关 -> 暂停总闸（含紧急事件）-> 免打扰时段 -> 冷却窗口 -> 每小时预算 -> 紧急度穿透」
 * 严格抑制频繁误打扰，被拦截的事件仍可静默沉淀至 Episodic Memory。
 */
public final class ProactivityEngine {

    private static final long ONE_HOUR_MS = 3_600_000L;

    public sealed interface Decision {
        record Allow(@NonNull String reason) implements Decision {
        }

        record Suppress(@NonNull String reason) implements Decision {
        }
    }

    private final AgentClock clock;
    @Nullable
    private final ZoneId fixedZoneId;
    private final Deque<Long> spokenTimestampsMs = new ArrayDeque<>();
    private ProactivityPolicy policy = ProactivityPolicy.BALANCED;
    private long lastSpokenAtMs = Long.MIN_VALUE;
    private volatile boolean paused;

    public ProactivityEngine(@NonNull AgentClock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.fixedZoneId = null;
    }

    public ProactivityEngine(@NonNull AgentClock clock, @NonNull ZoneId zoneId) {
        this.clock = Objects.requireNonNull(clock, "clock");
        this.fixedZoneId = Objects.requireNonNull(zoneId, "zoneId");
    }

    public synchronized void setPolicy(@NonNull ProactivityPolicy next) {
        this.policy = Objects.requireNonNull(next, "next");
    }

    @NonNull
    public synchronized ProactivityPolicy policy() {
        return policy;
    }

    public void setPaused(boolean paused) {
        this.paused = paused;
    }

    public boolean isPaused() {
        return paused;
    }

    @NonNull
    public synchronized Decision evaluate(int urgency, boolean userInActiveDialog, boolean globalEnabled) {
        return evaluate(urgency, true, userInActiveDialog, globalEnabled);
    }

    @NonNull
    public synchronized Decision evaluate(
            int urgency,
            boolean urgentBypassAllowed,
            boolean userInActiveDialog,
            boolean globalEnabled) {
        if (!globalEnabled) {
            return new Decision.Suppress("global_disabled");
        }
        if (paused) {
            return new Decision.Suppress("session_paused");
        }
        if (!policy.enabled()) {
            return new Decision.Suppress("proactivity_disabled");
        }
        long now = clock.nowMs();
        boolean urgentBypass = urgentBypassAllowed && urgency >= policy.minUrgencyToBypassCooldown();
        if (!urgentBypass && userInActiveDialog) {
            return new Decision.Suppress("user_in_active_dialog");
        }

        if (!urgentBypass && policy.suppressDuringQuietHours() && isQuietHour(now)) {
            return new Decision.Suppress("quiet_hours");
        }
        if (!urgentBypass && lastSpokenAtMs != Long.MIN_VALUE && (now - lastSpokenAtMs) < policy.cooldownMs()) {
            return new Decision.Suppress("cooldown_active");
        }
        pruneOldTimestamps(now);
        if (!urgentBypass && policy.maxProactivePerHour() > 0 && spokenTimestampsMs.size() >= policy.maxProactivePerHour()) {
            return new Decision.Suppress("hourly_budget_exhausted");
        }
        return new Decision.Allow(urgentBypass ? "urgent_bypass" : "policy_allowed");
    }

    public synchronized void recordProactiveUtterance() {
        long now = clock.nowMs();
        lastSpokenAtMs = now;
        pruneOldTimestamps(now);
        spokenTimestampsMs.addLast(now);
    }

    /**
     * 原子执行主动性门禁判定并在放行时立即记账（消除 check-then-act TOCTOU 竞态）。
     */
    @NonNull
    public synchronized Decision tryAcquire(int urgency, boolean userInActiveDialog, boolean globalEnabled) {
        return tryAcquire(urgency, true, userInActiveDialog, globalEnabled);
    }

    /**
     * 原子执行主动性门禁判定并在放行时立即记账；仅当 {@code urgentBypassAllowed == true}
     * 且紧急度达到穿透门限时才允许越过免打扰/活跃对话/冷却/小时预算。
     */
    @NonNull
    public synchronized Decision tryAcquire(
            int urgency,
            boolean urgentBypassAllowed,
            boolean userInActiveDialog,
            boolean globalEnabled) {
        Decision decision = evaluate(urgency, urgentBypassAllowed, userInActiveDialog, globalEnabled);
        if (decision instanceof Decision.Allow) {
            recordProactiveUtterance();
        }
        return decision;
    }

    public synchronized void reset() {
        lastSpokenAtMs = Long.MIN_VALUE;
        spokenTimestampsMs.clear();
        paused = false;
    }

    private void pruneOldTimestamps(long nowMs) {
        while (!spokenTimestampsMs.isEmpty() && (nowMs - spokenTimestampsMs.peekFirst()) > ONE_HOUR_MS) {
            spokenTimestampsMs.pollFirst();
        }
    }

    private boolean isQuietHour(long nowMs) {
        ZoneId activeZone = fixedZoneId != null ? fixedZoneId : ZoneId.systemDefault();
        int hour = Instant.ofEpochMilli(nowMs).atZone(activeZone).getHour();
        int start = policy.quietStartHour();
        int end = policy.quietEndHour();
        if (start == end) {
            return false;
        }
        if (start < end) {
            return hour >= start && hour < end;
        }
        // 跨午夜区间，如 23:00 -> 07:00
        return hour >= start || hour < end;
    }
}
