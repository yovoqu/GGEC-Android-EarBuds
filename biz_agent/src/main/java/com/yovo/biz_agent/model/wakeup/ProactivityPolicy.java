package com.yovo.biz_agent.model.wakeup;

/**
 * 主动性策略配置（控制持续陪伴流与后台例程的冷却、小时预算、免打扰与紧急穿透门限）。
 */
public record ProactivityPolicy(
        boolean enabled,
        long cooldownMs,
        int maxProactivePerHour,
        int minUrgencyToBypassCooldown,
        boolean suppressDuringQuietHours,
        int quietStartHour,
        int quietEndHour) {

    public static final ProactivityPolicy DISABLED =
            new ProactivityPolicy(false, 60_000L, 0, 10, false, 23, 7);

    public static final ProactivityPolicy BALANCED =
            new ProactivityPolicy(true, 30_000L, 12, 8, false, 23, 7);

    public static final ProactivityPolicy CONSERVATIVE =
            new ProactivityPolicy(true, 90_000L, 6, 9, true, 23, 7);

    public ProactivityPolicy {
        if (cooldownMs < 0L) {
            throw new IllegalArgumentException("cooldownMs must be >= 0");
        }
        if (maxProactivePerHour < 0) {
            throw new IllegalArgumentException("maxProactivePerHour must be >= 0");
        }
        if (quietStartHour < 0 || quietStartHour > 23 || quietEndHour < 0 || quietEndHour > 23) {
            throw new IllegalArgumentException("quiet hours must be in [0, 23]");
        }
    }
}
