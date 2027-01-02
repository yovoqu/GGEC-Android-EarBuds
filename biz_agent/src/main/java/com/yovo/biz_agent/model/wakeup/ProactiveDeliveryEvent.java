package com.yovo.biz_agent.model.wakeup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;
import java.util.Set;

/**
 * Permitted proactive companion delivery event emitted after passing sensitivity, domain, quiet-hour,
 * deduplication, and proactivity policy gates.
 */
public record ProactiveDeliveryEvent(
        @NonNull String eventId,
        @NonNull ProactiveHelpDomain domain,
        int urgency,
        @NonNull String topicKey,
        @NonNull String sceneSummary,
        @NonNull String helpIntent,
        @NonNull Set<ProactiveDeliveryChannel> targetChannels,
        @Nullable byte[] triggerImageBytes,
        @Nullable String triggerImageMimeType,
        long createdAtMs,
        @NonNull String composedMessage) {

    public ProactiveDeliveryEvent(
            @NonNull String eventId,
            @NonNull ProactiveHelpDomain domain,
            int urgency,
            @NonNull String topicKey,
            @NonNull String sceneSummary,
            @NonNull String helpIntent,
            @NonNull Set<ProactiveDeliveryChannel> targetChannels,
            @Nullable byte[] triggerImageBytes,
            @Nullable String triggerImageMimeType,
            long createdAtMs) {
        this(
                eventId,
                domain,
                urgency,
                topicKey,
                sceneSummary,
                helpIntent,
                targetChannels,
                triggerImageBytes,
                triggerImageMimeType,
                createdAtMs,
                helpIntent);
    }

    public ProactiveDeliveryEvent {
        Objects.requireNonNull(eventId, "eventId");
        Objects.requireNonNull(domain, "domain");
        Objects.requireNonNull(topicKey, "topicKey");
        Objects.requireNonNull(sceneSummary, "sceneSummary");
        Objects.requireNonNull(helpIntent, "helpIntent");
        Objects.requireNonNull(composedMessage, "composedMessage");
        targetChannels = Set.copyOf(Objects.requireNonNull(targetChannels, "targetChannels"));
        urgency = Math.max(1, Math.min(10, urgency));
        if (triggerImageBytes != null) {
            triggerImageBytes = triggerImageBytes.clone();
        }
    }

    @Override
    @Nullable
    public byte[] triggerImageBytes() {
        return triggerImageBytes != null ? triggerImageBytes.clone() : null;
    }

    @NonNull
    public ProactiveDeliveryEvent withComposedMessage(@NonNull String nextComposedMessage) {
        return new ProactiveDeliveryEvent(
                eventId,
                domain,
                urgency,
                topicKey,
                sceneSummary,
                helpIntent,
                targetChannels,
                triggerImageBytes,
                triggerImageMimeType,
                createdAtMs,
                Objects.requireNonNull(nextComposedMessage, "nextComposedMessage"));
    }
}
