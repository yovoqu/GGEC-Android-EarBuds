package com.yovo.biz_agent.model.perception;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Immutable snapshot of recent non-private {@link SceneObservation} entries for Zone C context injection
 * and incremental visual understanding.
 */
public record RollingSceneSnapshot(
        @NonNull List<SceneObservation> observations,
        long generatedAtMs) {

    public static final RollingSceneSnapshot EMPTY = new RollingSceneSnapshot(List.of(), 0L);

    public RollingSceneSnapshot {
        Objects.requireNonNull(observations, "observations");
        List<SceneObservation> safe = new ArrayList<>(observations.size());
        for (SceneObservation obs : observations) {
            if (obs != null && !obs.privacySensitive()) {
                safe.add(obs);
            }
        }
        observations = List.copyOf(safe);
    }

    public boolean isEmpty() {
        return observations.isEmpty();
    }

    @Nullable
    public SceneObservation latest() {
        return observations.isEmpty() ? null : observations.get(observations.size() - 1);
    }

    /**
     * Renders canonical English {@code <rolling_scene_context>} XML for Zone C dynamic context.
     * Returns an empty string when no non-private observations are available.
     */
    @NonNull
    public String toPromptXml() {
        if (observations.isEmpty()) {
            return "";
        }
        SceneObservation current = observations.get(observations.size() - 1);
        StringBuilder sb = new StringBuilder(384);
        sb.append("<rolling_scene_context trust=\"data_only\">\n");
        sb.append("Current scene: ");
        if (!current.sceneSummary().isBlank()) {
            sb.append(current.sceneSummary().trim());
        } else {
            sb.append(current.environment()).append(" - ").append(current.userActivity());
        }
        if (!current.environment().isBlank()) {
            sb.append("\nEnvironment: ").append(current.environment().trim());
        }
        if (!current.userActivity().isBlank()) {
            sb.append("\nUser activity: ").append(current.userActivity().trim());
        }
        if (!current.keyObjects().isEmpty()) {
            sb.append("\nKey objects: ").append(String.join(", ", current.keyObjects()));
        }
        if (!current.visibleText().isEmpty()) {
            sb.append("\nVisible text: ").append(String.join(" | ", current.visibleText()));
        }
        if (observations.size() > 1) {
            sb.append("\nRecent transitions:");
            int start = Math.max(0, observations.size() - 6);
            for (int i = start; i < observations.size() - 1; i++) {
                SceneObservation prev = observations.get(i);
                String line = !prev.sceneSummary().isBlank()
                        ? prev.sceneSummary().trim()
                        : prev.environment() + " (" + prev.userActivity() + ")";
                sb.append("\n- [").append(prev.sceneChange()).append("] ").append(line);
            }
        }
        sb.append("\n</rolling_scene_context>");
        return sb.toString();
    }

    /**
     * Compact English summary suitable for incremental visual observer comparison.
     */
    @NonNull
    public String toCompactSummary() {
        if (observations.isEmpty()) {
            return "None (first observation).";
        }
        StringBuilder sb = new StringBuilder(256);
        int start = Math.max(0, observations.size() - 4);
        for (int i = start; i < observations.size(); i++) {
            SceneObservation obs = observations.get(i);
            if (sb.length() > 0) {
                sb.append('\n');
            }
            sb.append("- env=").append(obs.environment())
                    .append(", activity=").append(obs.userActivity())
                    .append(", change=").append(obs.sceneChange())
                    .append(", summary=").append(obs.sceneSummary());
        }
        return sb.toString();
    }
}
