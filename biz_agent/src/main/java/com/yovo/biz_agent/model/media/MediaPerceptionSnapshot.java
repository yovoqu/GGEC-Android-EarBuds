package com.yovo.biz_agent.model.media;

import androidx.annotation.NonNull;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 媒体感知中枢对外暴露的不可变状态快照（挂载在 {@code AgentSessionSnapshot} 上，彻底取代硬编码的视觉布尔位）。
 */
public record MediaPerceptionSnapshot(
        @NonNull Set<MediaModality> activeModalities,
        @NonNull Set<MediaModality> modelSupportedModalities,
        @NonNull Map<MediaModality, Long> lastFrameAtMs,
        boolean lowPowerMode) {

    public static final MediaPerceptionSnapshot EMPTY =
            new MediaPerceptionSnapshot(Set.of(), Set.of(), Map.of(), false);

    public MediaPerceptionSnapshot {
        activeModalities = Set.copyOf(Objects.requireNonNull(activeModalities, "activeModalities"));
        modelSupportedModalities = Set.copyOf(Objects.requireNonNull(modelSupportedModalities, "modelSupportedModalities"));
        lastFrameAtMs = Map.copyOf(Objects.requireNonNull(lastFrameAtMs, "lastFrameAtMs"));
    }

    public boolean hasActiveModality(@NonNull MediaModality modality) {
        return activeModalities.contains(modality);
    }
}
