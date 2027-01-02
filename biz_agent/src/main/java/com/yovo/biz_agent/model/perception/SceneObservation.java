package com.yovo.biz_agent.model.perception;

import androidx.annotation.NonNull;

import java.util.List;
import java.util.Objects;

/**
 * Canonical English structured observation produced by continuous visual understanding.
 */
public record SceneObservation(
        long observedAtMs,
        @NonNull String environment,
        @NonNull String userActivity,
        @NonNull List<String> keyObjects,
        @NonNull List<String> visibleText,
        @NonNull String sceneChange,
        boolean privacySensitive,
        @NonNull String sceneSummary,
        @NonNull ProactiveCandidate proactiveCandidate) {

    public SceneObservation {
        Objects.requireNonNull(environment, "environment");
        Objects.requireNonNull(userActivity, "userActivity");
        keyObjects = List.copyOf(Objects.requireNonNull(keyObjects, "keyObjects"));
        visibleText = List.copyOf(Objects.requireNonNull(visibleText, "visibleText"));
        Objects.requireNonNull(sceneChange, "sceneChange");
        Objects.requireNonNull(sceneSummary, "sceneSummary");
        Objects.requireNonNull(proactiveCandidate, "proactiveCandidate");
    }
}
