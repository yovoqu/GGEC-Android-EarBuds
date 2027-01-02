package com.yovo.biz_agent.spi;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.media.PerceivedMediaFrame;
import com.yovo.biz_agent.model.perception.RollingSceneSnapshot;
import com.yovo.biz_agent.model.perception.SceneObservation;
import com.yovo.biz_agent.model.wakeup.CompanionPreferences;

import java.util.function.Consumer;

/**
 * Pluggable continuous visual understanding strategy SPI turning candidate image frames
 * into structured canonical English {@link SceneObservation} increments.
 */
public interface VisualUnderstandingStrategy {

    enum Mode {
        /** Asynchronous lightweight VLM observer decoupled from realtime audio connections. */
        ASYNC_VLM_OBSERVER,
        /** Native multimodal realtime vision stream fed under backpressure control. */
        NATIVE_REALTIME_VISION,
        /** Hybrid dual-track combining background async VLM with realtime multimodal sessions. */
        HYBRID_DUAL_TRACK
    }

    @NonNull
    Mode mode();

    void onCandidateFrame(
            @NonNull PerceivedMediaFrame frame,
            float deltaScore,
            @NonNull RollingSceneSnapshot sceneContext,
            @NonNull CompanionPreferences preferences,
            @NonNull Consumer<SceneObservation> sink);
}
