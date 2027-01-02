package com.yovo.biz_agent.model.wakeup;

import androidx.annotation.NonNull;

import java.util.Objects;
import java.util.Set;

/**
 * Pure Java, strictly device-agnostic user preferences governing the Personal Companion Agent's
 * proactive behavior: sensitivity preset, quiet hours, enabled help domains, and enabled delivery channels.
 *
 * <p>Hardware capture parameters (such as camera FPS / image upload interval) belong strictly to
 * endpoint device configuration, never to Agent preferences.</p>
 */
public record CompanionPreferences(
        @NonNull ProactiveSensitivityLevel sensitivity,
        boolean quietHoursEnabled,
        int quietStartHour,
        int quietEndHour,
        @NonNull Set<ProactiveHelpDomain> enabledHelpDomains,
        @NonNull Set<ProactiveDeliveryChannel> enabledDeliveryChannels) {

    public static final CompanionPreferences DEFAULT = new CompanionPreferences(
            ProactiveSensitivityLevel.BALANCED,
            true,
            23,
            7,
            ProactiveHelpDomain.allActive(),
            ProactiveDeliveryChannel.all());

    public CompanionPreferences {
        Objects.requireNonNull(sensitivity, "sensitivity");
        if (quietStartHour < 0 || quietStartHour > 23 || quietEndHour < 0 || quietEndHour > 23) {
            throw new IllegalArgumentException("quiet hours must be in [0, 23]");
        }
        enabledHelpDomains = Set.copyOf(Objects.requireNonNull(enabledHelpDomains, "enabledHelpDomains"));
        enabledDeliveryChannels = Set.copyOf(Objects.requireNonNull(enabledDeliveryChannels, "enabledDeliveryChannels"));
    }

    public boolean isDomainEnabled(@NonNull ProactiveHelpDomain domain) {
        Objects.requireNonNull(domain, "domain");
        return domain.isActionable() && enabledHelpDomains.contains(domain);
    }

    public boolean isChannelEnabled(@NonNull ProactiveDeliveryChannel channel) {
        Objects.requireNonNull(channel, "channel");
        return enabledDeliveryChannels.contains(channel);
    }

    @NonNull
    public ProactivityPolicy toProactivityPolicy() {
        return sensitivity.toProactivityPolicy(quietHoursEnabled, quietStartHour, quietEndHour);
    }
}
