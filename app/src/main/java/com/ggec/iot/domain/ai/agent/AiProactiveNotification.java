package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.model.AiCompanionPreferences;

import java.util.Arrays;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

/**
 * 已通过灵敏度与策略门控的主动陪伴触达领域事件（纯 Java，零 SDK/Android 依赖）。
 */
public record AiProactiveNotification(
        @NonNull String eventId,
        @NonNull AiCompanionPreferences.HelpDomain domain,
        int urgency,
        @NonNull String summary,
        @Nullable String helpIntent,
        @NonNull String message,
        @NonNull Set<AiCompanionPreferences.DeliveryChannel> channels,
        @Nullable byte[] triggerImageBytes,
        @Nullable String triggerImageMimeType,
        long createdAtMs) {

    public AiProactiveNotification {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(domain, "domain");
        Objects.requireNonNull(summary, "summary");
        urgency = Math.max(1, Math.min(10, urgency));
        helpIntent = (helpIntent != null && !helpIntent.isBlank()) ? helpIntent.trim() : null;
        if (message != null && !message.isBlank()) {
            message = message.trim();
        } else if (helpIntent != null) {
            message = helpIntent;
        } else {
            message = summary.trim();
        }
        if (channels == null || channels.isEmpty()) {
            channels = Set.of();
        } else {
            EnumSet<AiCompanionPreferences.DeliveryChannel> copy =
                    EnumSet.noneOf(AiCompanionPreferences.DeliveryChannel.class);
            for (AiCompanionPreferences.DeliveryChannel channel : channels) {
                if (channel != null) {
                    copy.add(channel);
                }
            }
            channels = Set.copyOf(copy);
        }
        triggerImageBytes = (triggerImageBytes != null && triggerImageBytes.length > 0)
                ? Arrays.copyOf(triggerImageBytes, triggerImageBytes.length)
                : null;
        triggerImageMimeType = (triggerImageBytes != null)
                ? ((triggerImageMimeType != null && !triggerImageMimeType.isBlank())
                        ? triggerImageMimeType.trim()
                        : "image/jpeg")
                : null;
        createdAtMs = Math.max(0L, createdAtMs);
    }

    @Nullable
    @Override
    public byte[] triggerImageBytes() {
        return triggerImageBytes == null ? null : Arrays.copyOf(triggerImageBytes, triggerImageBytes.length);
    }

    public boolean hasTriggerImage() {
        return triggerImageBytes != null && triggerImageBytes.length > 0;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof AiProactiveNotification that)) {
            return false;
        }
        return urgency == that.urgency
                && createdAtMs == that.createdAtMs
                && Objects.equals(eventId, that.eventId)
                && domain == that.domain
                && Objects.equals(summary, that.summary)
                && Objects.equals(helpIntent, that.helpIntent)
                && Objects.equals(message, that.message)
                && Objects.equals(channels, that.channels)
                && Arrays.equals(triggerImageBytes, that.triggerImageBytes)
                && Objects.equals(triggerImageMimeType, that.triggerImageMimeType);
    }

    @Override
    public int hashCode() {
        int result = Objects.hash(
                eventId, domain, urgency, summary, helpIntent, message, channels, triggerImageMimeType, createdAtMs);
        result = 31 * result + Arrays.hashCode(triggerImageBytes);
        return result;
    }

    @NonNull
    @Override
    public String toString() {
        return "AiProactiveNotification[eventId=" + eventId
                + ", domain=" + domain
                + ", urgency=" + urgency
                + ", summary=" + summary
                + ", message=" + message
                + ", channels=" + channels
                + ", triggerImageBytesLen=" + (triggerImageBytes == null ? 0 : triggerImageBytes.length)
                + ", createdAtMs=" + createdAtMs + "]";
    }
}
