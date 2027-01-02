package com.yovo.biz_agent.model.wakeup;

import androidx.annotation.NonNull;

/**
 * Four-level proactive companion sensitivity presets mapping user intent to deterministic gating parameters.
 */
public enum ProactiveSensitivityLevel {
    /** Completely silent proactively; responds only when directly engaged by the user. */
    OFF(1.0f, 11, 0L, 0, 10),
    /** Reserved: intervenes only on high-urgency safety or critical mistake-prevention moments. */
    RESERVED(0.35f, 8, 180_000L, 4, 9),
    /** Balanced default: combines key safety reminders with restrained, high-value daily assistance. */
    BALANCED(0.22f, 6, 60_000L, 10, 9),
    /** Proactive exploration mode: surfaces rich environmental, object, efficiency, and light companion cues. */
    PROACTIVE(0.12f, 4, 20_000L, 24, 9);

    private final float visualDeltaThreshold;
    private final int minUrgency;
    private final long cooldownMs;
    private final int maxProactivePerHour;
    private final int urgentBypassThreshold;

    ProactiveSensitivityLevel(
            float visualDeltaThreshold,
            int minUrgency,
            long cooldownMs,
            int maxProactivePerHour,
            int urgentBypassThreshold) {
        this.visualDeltaThreshold = visualDeltaThreshold;
        this.minUrgency = minUrgency;
        this.cooldownMs = cooldownMs;
        this.maxProactivePerHour = maxProactivePerHour;
        this.urgentBypassThreshold = urgentBypassThreshold;
    }

    public float visualDeltaThreshold() {
        return visualDeltaThreshold;
    }

    public int minUrgency() {
        return minUrgency;
    }

    public long cooldownMs() {
        return cooldownMs;
    }

    public int maxProactivePerHour() {
        return maxProactivePerHour;
    }

    @NonNull
    public ProactivityPolicy toProactivityPolicy(boolean quietHoursEnabled, int quietStart, int quietEnd) {
        boolean enabled = this != OFF;
        long effectiveCooldown = enabled ? cooldownMs : 60_000L;
        return new ProactivityPolicy(
                enabled,
                effectiveCooldown,
                maxProactivePerHour,
                urgentBypassThreshold,
                quietHoursEnabled,
                quietStart,
                quietEnd);
    }
}
