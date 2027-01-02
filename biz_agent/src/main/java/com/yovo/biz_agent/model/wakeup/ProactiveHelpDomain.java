package com.yovo.biz_agent.model.wakeup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.EnumSet;
import java.util.Locale;
import java.util.Set;

/**
 * Configurable proactive companion help domains.
 */
public enum ProactiveHelpDomain {
    /** Safety alerts and mistake prevention (e.g., obstacles, hazards, expiration dates, forgotten essentials). */
    SAFETY_ERROR,
    /** Environment and object assistance (e.g., translating foreign signs/menus, explaining landmarks or items). */
    ENVIRONMENT_OBJECT,
    /** Daily life and productivity bridging using personal context, schedules, or recalled memories. */
    LIFE_EFFICIENCY,
    /** Light emotional support and unobtrusive situational companionship. */
    EMOTIONAL_COMPANION,
    /** Sentinel value indicating no actionable proactive domain. */
    NONE;

    private static final Set<ProactiveHelpDomain> ALL_ACTIVE = Set.copyOf(EnumSet.of(
            SAFETY_ERROR,
            ENVIRONMENT_OBJECT,
            LIFE_EFFICIENCY,
            EMOTIONAL_COMPANION));

    public boolean isActionable() {
        return this != NONE;
    }

    @NonNull
    public static Set<ProactiveHelpDomain> allActive() {
        return ALL_ACTIVE;
    }

    @NonNull
    public static ProactiveHelpDomain fromWireName(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return NONE;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_');
        try {
            return ProactiveHelpDomain.valueOf(normalized);
        } catch (IllegalArgumentException ignored) {
            return NONE;
        }
    }
}
