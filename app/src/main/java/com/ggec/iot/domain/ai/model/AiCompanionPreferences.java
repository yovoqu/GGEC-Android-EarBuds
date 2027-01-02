package com.ggec.iot.domain.ai.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Collection;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * GGEC Bot Agent 主动陪伴行为偏好（纯 Java、完全设备无关的领域模型）：
 * <ul>
 *   <li>4 档主动灵敏度（{@link Sensitivity}）；</li>
 *   <li>独立免打扰时段（{@code quietStartHour} – {@code quietEndHour}，24 小时制）；</li>
 *   <li>4 大可配置帮助场景开关（{@link HelpDomain}）；</li>
 *   <li>4 种可配置触达渠道开关（{@link DeliveryChannel}）。</li>
 * </ul>
 *
 * <p>具体硬件终端的采集帧率/码率等物理参数归属设备侧配置，绝不耦合进 Agent 偏好模型。</p>
 */
public record AiCompanionPreferences(
        @NonNull Sensitivity sensitivity,
        boolean quietHoursEnabled,
        int quietStartHour,
        int quietEndHour,
        @NonNull Set<HelpDomain> enabledHelpDomains,
        @NonNull Set<DeliveryChannel> enabledDeliveryChannels) {

    public static final int DEFAULT_QUIET_START_HOUR = 23;
    public static final int DEFAULT_QUIET_END_HOUR = 7;

    public enum Sensitivity {
        OFF,
        RESERVED,
        BALANCED,
        PROACTIVE;

        @NonNull
        public static Optional<Sensitivity> fromName(@Nullable String name) {
            if (name == null) {
                return Optional.empty();
            }
            for (Sensitivity value : values()) {
                if (value.name().equals(name)) {
                    return Optional.of(value);
                }
            }
            return Optional.empty();
        }
    }

    public enum HelpDomain {
        SAFETY_ERROR,
        ENVIRONMENT_OBJECT,
        LIFE_EFFICIENCY,
        EMOTIONAL_COMPANION;

        @NonNull
        public static Optional<HelpDomain> fromName(@Nullable String name) {
            if (name == null) {
                return Optional.empty();
            }
            for (HelpDomain value : values()) {
                if (value.name().equals(name)) {
                    return Optional.of(value);
                }
            }
            return Optional.empty();
        }
    }

    public enum DeliveryChannel {
        VOICE_WHISPER,
        CHAT_TIMELINE_CARD,
        ORB_MICRO_BUBBLE,
        SYSTEM_NOTIFICATION;

        @NonNull
        public static Optional<DeliveryChannel> fromName(@Nullable String name) {
            if (name == null) {
                return Optional.empty();
            }
            for (DeliveryChannel value : values()) {
                if (value.name().equals(name)) {
                    return Optional.of(value);
                }
            }
            return Optional.empty();
        }
    }

    public static final AiCompanionPreferences DEFAULT = new AiCompanionPreferences(
            Sensitivity.BALANCED,
            true,
            DEFAULT_QUIET_START_HOUR,
            DEFAULT_QUIET_END_HOUR,
            Set.of(
                    HelpDomain.SAFETY_ERROR,
                    HelpDomain.ENVIRONMENT_OBJECT,
                    HelpDomain.LIFE_EFFICIENCY,
                    HelpDomain.EMOTIONAL_COMPANION),
            Set.of(
                    DeliveryChannel.VOICE_WHISPER,
                    DeliveryChannel.CHAT_TIMELINE_CARD,
                    DeliveryChannel.ORB_MICRO_BUBBLE,
                    DeliveryChannel.SYSTEM_NOTIFICATION));

    public AiCompanionPreferences {
        Objects.requireNonNull(sensitivity, "sensitivity");
        quietStartHour = normalizeHour(quietStartHour);
        quietEndHour = normalizeHour(quietEndHour);
        enabledHelpDomains = copyEnumSet(enabledHelpDomains, HelpDomain.class);
        enabledDeliveryChannels = copyEnumSet(enabledDeliveryChannels, DeliveryChannel.class);
    }

    @NonNull
    public static Builder builder() {
        return DEFAULT.toBuilder();
    }

    @NonNull
    public Builder toBuilder() {
        return new Builder(this);
    }

    @NonNull
    public AiCompanionPreferences withSensitivity(@NonNull Sensitivity next) {
        return new AiCompanionPreferences(
                next,
                quietHoursEnabled,
                quietStartHour,
                quietEndHour,
                enabledHelpDomains,
                enabledDeliveryChannels);
    }

    @NonNull
    public AiCompanionPreferences withQuietHoursEnabled(boolean enabled) {
        return new AiCompanionPreferences(
                sensitivity,
                enabled,
                quietStartHour,
                quietEndHour,
                enabledHelpDomains,
                enabledDeliveryChannels);
    }

    @NonNull
    public AiCompanionPreferences withQuietHours(int startHour, int endHour) {
        return new AiCompanionPreferences(
                sensitivity,
                quietHoursEnabled,
                startHour,
                endHour,
                enabledHelpDomains,
                enabledDeliveryChannels);
    }

    @NonNull
    public AiCompanionPreferences withEnabledHelpDomains(@NonNull Collection<HelpDomain> domains) {
        Objects.requireNonNull(domains, "domains");
        return new AiCompanionPreferences(
                sensitivity,
                quietHoursEnabled,
                quietStartHour,
                quietEndHour,
                copyEnumSet(domains, HelpDomain.class),
                enabledDeliveryChannels);
    }

    @NonNull
    public AiCompanionPreferences withHelpDomainEnabled(@NonNull HelpDomain domain, boolean enabled) {
        Objects.requireNonNull(domain, "domain");
        EnumSet<HelpDomain> next = enabledHelpDomains.isEmpty()
                ? EnumSet.noneOf(HelpDomain.class)
                : EnumSet.copyOf(enabledHelpDomains);
        if (enabled) {
            next.add(domain);
        } else {
            next.remove(domain);
        }
        return withEnabledHelpDomains(next);
    }

    @NonNull
    public AiCompanionPreferences withEnabledDeliveryChannels(@NonNull Collection<DeliveryChannel> channels) {
        Objects.requireNonNull(channels, "channels");
        return new AiCompanionPreferences(
                sensitivity,
                quietHoursEnabled,
                quietStartHour,
                quietEndHour,
                enabledHelpDomains,
                copyEnumSet(channels, DeliveryChannel.class));
    }

    @NonNull
    public AiCompanionPreferences withDeliveryChannelEnabled(@NonNull DeliveryChannel channel, boolean enabled) {
        Objects.requireNonNull(channel, "channel");
        EnumSet<DeliveryChannel> next = enabledDeliveryChannels.isEmpty()
                ? EnumSet.noneOf(DeliveryChannel.class)
                : EnumSet.copyOf(enabledDeliveryChannels);
        if (enabled) {
            next.add(channel);
        } else {
            next.remove(channel);
        }
        return withEnabledDeliveryChannels(next);
    }

    private static int normalizeHour(int hour) {
        return Math.max(0, Math.min(23, hour));
    }

    @NonNull
    private static <E extends Enum<E>> Set<E> copyEnumSet(
            @Nullable Collection<E> source,
            @NonNull Class<E> enumType) {
        if (source == null || source.isEmpty()) {
            return Set.of();
        }
        EnumSet<E> copy = EnumSet.noneOf(enumType);
        for (E item : source) {
            if (item != null) {
                copy.add(item);
            }
        }
        return Set.copyOf(copy);
    }

    public static final class Builder {
        private Sensitivity sensitivity;
        private boolean quietHoursEnabled;
        private int quietStartHour;
        private int quietEndHour;
        private EnumSet<HelpDomain> enabledHelpDomains;
        private EnumSet<DeliveryChannel> enabledDeliveryChannels;

        private Builder(@NonNull AiCompanionPreferences seed) {
            this.sensitivity = seed.sensitivity;
            this.quietHoursEnabled = seed.quietHoursEnabled;
            this.quietStartHour = seed.quietStartHour;
            this.quietEndHour = seed.quietEndHour;
            this.enabledHelpDomains = seed.enabledHelpDomains.isEmpty()
                    ? EnumSet.noneOf(HelpDomain.class)
                    : EnumSet.copyOf(seed.enabledHelpDomains);
            this.enabledDeliveryChannels = seed.enabledDeliveryChannels.isEmpty()
                    ? EnumSet.noneOf(DeliveryChannel.class)
                    : EnumSet.copyOf(seed.enabledDeliveryChannels);
        }

        @NonNull
        public Builder sensitivity(@NonNull Sensitivity sensitivity) {
            this.sensitivity = Objects.requireNonNull(sensitivity, "sensitivity");
            return this;
        }

        @NonNull
        public Builder quietHoursEnabled(boolean enabled) {
            this.quietHoursEnabled = enabled;
            return this;
        }

        @NonNull
        public Builder quietStartHour(int hour) {
            this.quietStartHour = hour;
            return this;
        }

        @NonNull
        public Builder quietEndHour(int hour) {
            this.quietEndHour = hour;
            return this;
        }

        @NonNull
        public Builder enabledHelpDomains(@NonNull Collection<HelpDomain> domains) {
            Objects.requireNonNull(domains, "domains");
            this.enabledHelpDomains = EnumSet.noneOf(HelpDomain.class);
            for (HelpDomain domain : domains) {
                if (domain != null) {
                    this.enabledHelpDomains.add(domain);
                }
            }
            return this;
        }

        @NonNull
        public Builder enabledDeliveryChannels(@NonNull Collection<DeliveryChannel> channels) {
            Objects.requireNonNull(channels, "channels");
            this.enabledDeliveryChannels = EnumSet.noneOf(DeliveryChannel.class);
            for (DeliveryChannel channel : channels) {
                if (channel != null) {
                    this.enabledDeliveryChannels.add(channel);
                }
            }
            return this;
        }

        @NonNull
        public AiCompanionPreferences build() {
            return new AiCompanionPreferences(
                    sensitivity,
                    quietHoursEnabled,
                    quietStartHour,
                    quietEndHour,
                    enabledHelpDomains,
                    enabledDeliveryChannels);
        }
    }
}
