package com.yovo.biz_agent.internal.kernel.wakeup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.model.perception.ProactiveCandidate;
import com.yovo.biz_agent.model.perception.SceneObservation;
import com.yovo.biz_agent.model.wakeup.CompanionPreferences;
import com.yovo.biz_agent.model.wakeup.ProactiveDeliveryEvent;
import com.yovo.biz_agent.model.wakeup.ProactiveHelpDomain;
import com.yovo.biz_agent.model.wakeup.ProactiveSensitivityLevel;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * Evaluates structured visual {@link SceneObservation} candidates against {@link CompanionPreferences}
 * (sensitivity preset, enabled help domains, enabled delivery channels, 10-minute topic deduplication,
 * social/active-dialog protection, and {@link ProactivityEngine#tryAcquire}) and emits a
 * {@link ProactiveDeliveryEvent} when permitted.
 */
public final class MultimodalProactivityArbiter {

    public static final long DEFAULT_TOPIC_COOLDOWN_MS = 10L * 60_000L;

    public sealed interface Decision {
        record Emit(
                @NonNull ProactiveDeliveryEvent event,
                @NonNull String reason) implements Decision {
        }

        record Suppress(@NonNull String reason) implements Decision {
        }
    }

    private final ProactivityEngine proactivityEngine;
    private final AgentClock clock;
    private final long topicCooldownMs;
    private final Map<String, Long> topicLastDeliveredAtMs = new LinkedHashMap<>();

    private CompanionPreferences preferences = CompanionPreferences.DEFAULT;

    public MultimodalProactivityArbiter(
            @NonNull ProactivityEngine proactivityEngine,
            @NonNull AgentClock clock) {
        this(proactivityEngine, clock, DEFAULT_TOPIC_COOLDOWN_MS);
    }

    public MultimodalProactivityArbiter(
            @NonNull ProactivityEngine proactivityEngine,
            @NonNull AgentClock clock,
            long topicCooldownMs) {
        this.proactivityEngine = Objects.requireNonNull(proactivityEngine, "proactivityEngine");
        this.clock = Objects.requireNonNull(clock, "clock");
        if (topicCooldownMs < 0L) {
            throw new IllegalArgumentException("topicCooldownMs must be >= 0");
        }
        this.topicCooldownMs = topicCooldownMs;
    }

    /**
     * Updates active companion preferences and synchronizes the underlying {@link ProactivityEngine} policy.
     */
    public synchronized void setPreferences(@NonNull CompanionPreferences next) {
        this.preferences = Objects.requireNonNull(next, "next");
        this.proactivityEngine.setPolicy(next.toProactivityPolicy());
    }

    @NonNull
    public synchronized CompanionPreferences preferences() {
        return preferences;
    }

    @NonNull
    public synchronized Decision evaluate(
            @NonNull SceneObservation observation,
            @Nullable byte[] triggerImageBytes,
            @Nullable String triggerImageMimeType,
            boolean userInActiveDialog,
            boolean socialConversationActive,
            boolean globalEnabled) {
        Objects.requireNonNull(observation, "observation");

        // 1. Privacy hard-block
        if (observation.privacySensitive()) {
            return new Decision.Suppress("privacy_sensitive");
        }

        // 2. Candidate presence & actionable domain check
        ProactiveCandidate candidate = observation.proactiveCandidate();
        if (!candidate.shouldConsider() || !candidate.domain().isActionable()) {
            return new Decision.Suppress("no_proactive_candidate");
        }

        // 3. Sensitivity OFF check
        ProactiveSensitivityLevel level = preferences.sensitivity();
        if (level == ProactiveSensitivityLevel.OFF) {
            return new Decision.Suppress("sensitivity_off");
        }

        // 4. Enabled domain toggle check
        if (!preferences.isDomainEnabled(candidate.domain())) {
            return new Decision.Suppress("domain_disabled:" + candidate.domain().name());
        }

        // 5. Enabled delivery channels check
        if (preferences.enabledDeliveryChannels().isEmpty()) {
            return new Decision.Suppress("no_delivery_channels");
        }

        // 6. Minimum urgency threshold for active sensitivity level
        if (candidate.urgency() < level.minUrgency()) {
            return new Decision.Suppress("below_min_urgency");
        }

        // 7. Topic deduplication cooldown (10 min default)
        long nowMs = clock.nowMs();
        pruneExpiredTopicsLocked(nowMs);
        String topicKey = normalizeTopicKey(observation, candidate);
        Long lastDelivered = topicLastDeliveredAtMs.get(topicKey);
        if (lastDelivered != null && (nowMs - lastDelivered) < topicCooldownMs) {
            return new Decision.Suppress("topic_cooldown");
        }

        // 8. Global gate, pause, social/active dialog protection, quiet hours, cooldown & hourly budget
        // Only SAFETY_ERROR candidates may trigger urgent bypass across quiet hours / active dialog / cooldown
        boolean busyDialog = userInActiveDialog || socialConversationActive;
        boolean urgentBypassAllowed = candidate.domain() == ProactiveHelpDomain.SAFETY_ERROR;
        ProactivityEngine.Decision engineDecision = proactivityEngine.tryAcquire(
                candidate.urgency(), urgentBypassAllowed, busyDialog, globalEnabled);
        if (engineDecision instanceof ProactivityEngine.Decision.Suppress sup) {
            return new Decision.Suppress(sup.reason());
        }

        topicLastDeliveredAtMs.put(topicKey, nowMs);
        String helpIntent = !candidate.suggestedHelpIntent().isBlank()
                ? candidate.suggestedHelpIntent().trim()
                : (!candidate.reason().isBlank() ? candidate.reason().trim() : observation.sceneSummary().trim());

        ProactiveDeliveryEvent event = new ProactiveDeliveryEvent(
                "pro_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12),
                candidate.domain(),
                candidate.urgency(),
                topicKey,
                observation.sceneSummary().trim(),
                helpIntent,
                preferences.enabledDeliveryChannels(),
                triggerImageBytes,
                triggerImageMimeType,
                nowMs);

        String allowReason = engineDecision instanceof ProactivityEngine.Decision.Allow allow
                ? allow.reason()
                : "allowed";
        return new Decision.Emit(event, allowReason);
    }

    public synchronized void reset() {
        topicLastDeliveredAtMs.clear();
    }

    private void pruneExpiredTopicsLocked(long nowMs) {
        Iterator<Map.Entry<String, Long>> it = topicLastDeliveredAtMs.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Long> entry = it.next();
            if ((nowMs - entry.getValue()) >= topicCooldownMs) {
                it.remove();
            }
        }
    }

    @NonNull
    private static String normalizeTopicKey(
            @NonNull SceneObservation observation,
            @NonNull ProactiveCandidate candidate) {
        String raw = candidate.topicKey().trim();
        if (!raw.isEmpty()) {
            return raw.toLowerCase(Locale.ROOT);
        }
        return (candidate.domain().name() + ":" + observation.environment().trim())
                .toLowerCase(Locale.ROOT);
    }
}
