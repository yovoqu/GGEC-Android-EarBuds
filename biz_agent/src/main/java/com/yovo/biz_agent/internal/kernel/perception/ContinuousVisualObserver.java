package com.yovo.biz_agent.internal.kernel.perception;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.media.PerceivedMediaFrame;
import com.yovo.biz_agent.model.perception.RollingSceneSnapshot;
import com.yovo.biz_agent.model.perception.SceneObservation;
import com.yovo.biz_agent.model.wakeup.CompanionPreferences;
import com.yovo.biz_agent.model.wakeup.ProactiveSensitivityLevel;
import com.yovo.biz_agent.spi.VisualUnderstandingStrategy;

import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Orchestrates continuous visual perception:
 * {@link FrameChangeGate} -> {@link VisualUnderstandingStrategy} -> {@link RollingSceneBuffer}
 * -> proactive arbiter callback and high-value non-private memory episode escalation.
 *
 * <p>Cadence rules (strictly device-agnostic; adapts purely to incoming frame rate and sensitivity):
 * <ul>
 *   <li>Uses {@link ProactiveSensitivityLevel} to pick minimum analysis interval, delta threshold,
 *       and static heartbeat fallback without assuming any hardware capture FPS;</li>
 *   <li>When {@link VisualUnderstandingStrategy.Mode#HYBRID_DUAL_TRACK} is active alongside an open realtime session
 *       with native {@code VISION_IMAGE} uplink, uses a gentle cadence so scene transitions (e.g. hazards, signs,
 *       documents) are still caught promptly while avoiding redundant VLM calls on static scenes;</li>
 *   <li>When {@link ProactiveSensitivityLevel#OFF} is set, continues passive scene caching at a conservative cadence
 *       ({@code delta >= 0.35}, interval >= 15s) so the user can still ask "what did I see earlier?",
 *       while skipping proactive arbitration completely (zero interruptions).</li>
 * </ul>
 */
public final class ContinuousVisualObserver {

    private static final String TAG = "ContinuousVisualObserver";
    static final float PASSIVE_OFF_DELTA_THRESHOLD = 0.35f;
    static final float HYBRID_REALTIME_MIN_DELTA_THRESHOLD = 0.20f;
    static final long PASSIVE_OFF_MIN_INTERVAL_MS = 15_000L;
    static final long HYBRID_REALTIME_MIN_INTERVAL_MS = 8_000L;
    private static final long ACTIVE_MIN_INTERVAL_PROACTIVE_MS = 3_000L;
    private static final long ACTIVE_MIN_INTERVAL_BALANCED_MS = 5_000L;
    private static final long ACTIVE_MIN_INTERVAL_RESERVED_MS = 8_000L;
    private static final long ACTIVE_HEARTBEAT_MS = 60_000L;
    private static final long CALM_HEARTBEAT_MS = 90_000L;

    private final FrameChangeGate frameChangeGate;
    private final RollingSceneBuffer rollingSceneBuffer;
    private final AgentClock clock;
    private final AgentLogger logger;
    private final Executor workExecutor;
    private final BooleanSupplier enabledSupplier;
    private final BooleanSupplier realtimeVisionActiveSupplier;
    @Nullable
    private final BiConsumer<SceneObservation, PerceivedMediaFrame> observationConsumer;
    @Nullable
    private final Consumer<SceneObservation> highValueEpisodeConsumer;

    private volatile VisualUnderstandingStrategy strategy;
    private volatile CompanionPreferences preferences = CompanionPreferences.DEFAULT;

    public ContinuousVisualObserver(
            @NonNull FrameChangeGate frameChangeGate,
            @NonNull RollingSceneBuffer rollingSceneBuffer,
            @NonNull VisualUnderstandingStrategy initialStrategy,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull Executor workExecutor,
            @NonNull BooleanSupplier enabledSupplier,
            @Nullable BiConsumer<SceneObservation, PerceivedMediaFrame> observationConsumer,
            @Nullable Consumer<SceneObservation> highValueEpisodeConsumer) {
        this(frameChangeGate, rollingSceneBuffer, initialStrategy, clock, logger, workExecutor,
                enabledSupplier, () -> false, observationConsumer, highValueEpisodeConsumer);
    }

    public ContinuousVisualObserver(
            @NonNull FrameChangeGate frameChangeGate,
            @NonNull RollingSceneBuffer rollingSceneBuffer,
            @NonNull VisualUnderstandingStrategy initialStrategy,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull Executor workExecutor,
            @NonNull BooleanSupplier enabledSupplier,
            @NonNull BooleanSupplier realtimeVisionActiveSupplier,
            @Nullable BiConsumer<SceneObservation, PerceivedMediaFrame> observationConsumer,
            @Nullable Consumer<SceneObservation> highValueEpisodeConsumer) {
        this.frameChangeGate = Objects.requireNonNull(frameChangeGate, "frameChangeGate");
        this.rollingSceneBuffer = Objects.requireNonNull(rollingSceneBuffer, "rollingSceneBuffer");
        this.strategy = Objects.requireNonNull(initialStrategy, "initialStrategy");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.workExecutor = Objects.requireNonNull(workExecutor, "workExecutor");
        this.enabledSupplier = Objects.requireNonNull(enabledSupplier, "enabledSupplier");
        this.realtimeVisionActiveSupplier = Objects.requireNonNull(
                realtimeVisionActiveSupplier, "realtimeVisionActiveSupplier");
        this.observationConsumer = observationConsumer;
        this.highValueEpisodeConsumer = highValueEpisodeConsumer;
    }

    public void setStrategy(@NonNull VisualUnderstandingStrategy strategy) {
        this.strategy = Objects.requireNonNull(strategy, "strategy");
    }

    @NonNull
    public VisualUnderstandingStrategy strategy() {
        return strategy;
    }

    public void setPreferences(@NonNull CompanionPreferences preferences) {
        this.preferences = Objects.requireNonNull(preferences, "preferences");
    }

    @NonNull
    public CompanionPreferences preferences() {
        return preferences;
    }

    @NonNull
    public RollingSceneBuffer rollingSceneBuffer() {
        return rollingSceneBuffer;
    }

    @NonNull
    public RollingSceneSnapshot snapshot() {
        return rollingSceneBuffer.snapshot();
    }

    public void reset() {
        frameChangeGate.reset();
        rollingSceneBuffer.clear();
    }

    /**
     * Entry point hooked from {@link MediaPerceptionHub}; returns immediately without blocking the caller.
     */
    public void onFrame(@NonNull PerceivedMediaFrame frame) {
        Objects.requireNonNull(frame, "frame");
        if (frame.modality() != MediaModality.IMAGE) {
            return;
        }
        if (!enabledSupplier.getAsBoolean()) {
            return;
        }
        CompanionPreferences activePrefs = preferences;
        VisualUnderstandingStrategy activeStrategy = strategy;
        boolean passiveOnly = activePrefs.sensitivity() == ProactiveSensitivityLevel.OFF;
        boolean realtimeVisionActive = realtimeVisionActiveSupplier.getAsBoolean();

        long minIntervalMs;
        long heartbeatMs;
        float deltaThreshold;

        if (passiveOnly) {
            // Passive scene caching: remember what the user saw while never proactively interrupting
            deltaThreshold = PASSIVE_OFF_DELTA_THRESHOLD;
            minIntervalMs = PASSIVE_OFF_MIN_INTERVAL_MS;
            heartbeatMs = CALM_HEARTBEAT_MS;
        } else {
            deltaThreshold = activePrefs.sensitivity().visualDeltaThreshold();
            minIntervalMs = switch (activePrefs.sensitivity()) {
                case PROACTIVE -> ACTIVE_MIN_INTERVAL_PROACTIVE_MS;
                case BALANCED -> ACTIVE_MIN_INTERVAL_BALANCED_MS;
                case RESERVED, OFF -> ACTIVE_MIN_INTERVAL_RESERVED_MS;
            };
            heartbeatMs = ACTIVE_HEARTBEAT_MS;
            if (activeStrategy.mode() == VisualUnderstandingStrategy.Mode.HYBRID_DUAL_TRACK
                    && realtimeVisionActive) {
                // Realtime session already has native VISION_IMAGE uplink: keep async VLM calm on static
                // scenes while remaining responsive to genuine scene transitions at PROACTIVE/BALANCED sensitivity.
                minIntervalMs = Math.max(minIntervalMs,
                        activePrefs.sensitivity() == ProactiveSensitivityLevel.PROACTIVE
                                ? 5_000L
                                : HYBRID_REALTIME_MIN_INTERVAL_MS);
                deltaThreshold = activePrefs.sensitivity() == ProactiveSensitivityLevel.PROACTIVE
                        ? Math.max(deltaThreshold, 0.16f)
                        : Math.max(deltaThreshold, HYBRID_REALTIME_MIN_DELTA_THRESHOLD);
                heartbeatMs = CALM_HEARTBEAT_MS;
            }
        }

        long nowMs = frame.capturedAtMs() > 0L ? frame.capturedAtMs() : clock.nowMs();
        FrameChangeGate.Decision gateDecision = frameChangeGate.evaluateAndAcquire(
                frame, nowMs, deltaThreshold, minIntervalMs, heartbeatMs);
        if (!gateDecision.accepted()) {
            return;
        }

        try {
            workExecutor.execute(() -> {
                try {
                    RollingSceneSnapshot context = rollingSceneBuffer.snapshot();
                    activeStrategy.onCandidateFrame(
                            frame,
                            gateDecision.deltaScore(),
                            context,
                            activePrefs,
                            observation -> handleObservation(observation, frame, passiveOnly));
                } catch (RuntimeException ex) {
                    logger.w(TAG, "Visual understanding strategy error: " + ex.getMessage());
                } finally {
                    frameChangeGate.releaseInFlight();
                }
            });
        } catch (RuntimeException ex) {
            frameChangeGate.releaseInFlight();
            logger.w(TAG, "Failed to schedule visual observer task: " + ex.getMessage());
        }
    }

    private void handleObservation(
            @Nullable SceneObservation observation,
            @NonNull PerceivedMediaFrame sourceFrame,
            boolean passiveOnly) {
        if (observation == null) {
            return;
        }
        if (observation.privacySensitive()) {
            // Privacy shield: never record sensitive frames into rolling context, memory, or proactivity
            logger.i(TAG, "Privacy shield suppressed sensitive visual frame (not stored, not announced)");
            return;
        }
        boolean stored = rollingSceneBuffer.record(observation);
        if (!stored) {
            return;
        }
        logger.i(TAG, "Visual observation recorded env=" + observation.environment()
                + " change=" + observation.sceneChange()
                + " candidate=" + observation.proactiveCandidate().shouldConsider()
                + " domain=" + observation.proactiveCandidate().domain().name()
                + " urgency=" + observation.proactiveCandidate().urgency()
                + " summary=" + observation.sceneSummary());
        if (!passiveOnly && observationConsumer != null) {
            observationConsumer.accept(observation, sourceFrame);
        }
        if (highValueEpisodeConsumer != null && isHighValueTransition(observation)) {
            highValueEpisodeConsumer.accept(observation);
        }
    }

    static boolean isHighValueTransition(@NonNull SceneObservation observation) {
        if (observation.privacySensitive()) {
            return false;
        }
        if (observation.proactiveCandidate().shouldConsider()) {
            return true;
        }
        String change = observation.sceneChange();
        return "major".equalsIgnoreCase(change) || "moderate".equalsIgnoreCase(change);
    }
}
