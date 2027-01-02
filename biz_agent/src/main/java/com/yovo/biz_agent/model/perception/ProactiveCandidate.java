package com.yovo.biz_agent.model.perception;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.wakeup.ProactiveHelpDomain;

import java.util.Objects;

/**
 * Structured proactive help proposal attached to a {@link SceneObservation}.
 */
public record ProactiveCandidate(
        boolean shouldConsider,
        @NonNull ProactiveHelpDomain domain,
        int urgency,
        @NonNull String topicKey,
        @NonNull String reason,
        @NonNull String suggestedHelpIntent) {

    public static final ProactiveCandidate NONE = new ProactiveCandidate(
            false,
            ProactiveHelpDomain.NONE,
            1,
            "",
            "",
            "");

    public ProactiveCandidate {
        Objects.requireNonNull(domain, "domain");
        Objects.requireNonNull(topicKey, "topicKey");
        Objects.requireNonNull(reason, "reason");
        Objects.requireNonNull(suggestedHelpIntent, "suggestedHelpIntent");
        urgency = Math.max(1, Math.min(10, urgency));
    }
}
