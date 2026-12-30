package com.yovo.biz_agent.internal.kernel.wakeup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.kernel.pipeline.PcmLevelMeter;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.wakeup.EndpointCapabilities;
import com.yovo.biz_agent.model.wakeup.EndpointTrigger;
import com.yovo.biz_agent.model.wakeup.VadWakeupMode;
import com.yovo.biz_agent.model.wakeup.WakeupMode;
import com.yovo.biz_agent.model.wakeup.WakeupPolicy;
import com.yovo.biz_agent.model.wakeup.WakeupStandbyStatus;
import com.yovo.biz_agent.spi.WakeupDetector;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 离线唤醒路由器与主动性门控：
 * <ul>
 *   <li>仅维护离线待命态 {@link WakeupStandbyStatus}（{@code DORMANT / ARMED / VERIFYING}），单向路由；</li>
 *   <li>每个端点独立持有 {@link PcmLevelMeter} 与 {@link PreRollAudioRingBuffer}，互不污染；</li>
 *   <li>所有 ML {@link WakeupDetector#evaluate} 推理与外部回调均在锁外执行，杜绝死锁与 UI 卡顿；</li>
 *   <li>使用原子 {@code openingSession} 守卫消除唤醒命中至会话建立窗口内的并发双触发竞态。</li>
 * </ul>
 */
public final class WakeupEngine {

    private static final String TAG = "WakeupRouter";
    private static final float EDGE_VAD_SPEECH_THRESHOLD = 0.05f;
    static final long OPENING_SESSION_GUARD_TIMEOUT_MS = 5_000L;

    public interface Actions {
        boolean isGlobalEnabled();

        boolean isRealtimeActive();

        default boolean isUserInActiveTurn() {
            return isRealtimeActive();
        }

        void onExplicitSessionRequested(@NonNull String endpointId, boolean singleTurn, boolean interactiveUi);

        void onExplicitSessionStopped(@NonNull String endpointId, @NonNull EndpointTrigger.StopReason reason);

        void onHybridWakeupAccepted(
                @NonNull String endpointId,
                @Nullable String keyword,
                float confidence,
                @NonNull byte[] preRollPcm16,
                int sampleRateHz);

        default void onPhysicalActivityStart(
                @NonNull String endpointId,
                boolean standaloneAudio,
                boolean allowEphemeral,
                @Nullable String turnToken) {
        }

        default void onPhysicalActivityEnd(
                @NonNull String endpointId,
                boolean standaloneAudio,
                @Nullable String turnToken) {
        }

        void onAmbientStreamChanged(
                @NonNull String endpointId,
                @NonNull Set<MediaModality> activeModalities);

        void onProactiveEventAllowed(@NonNull String source, @NonNull String payloadJson, int urgency);

        void onProactiveEventSuppressed(@NonNull String source, @NonNull String payloadJson, @NonNull String reason);

        void onEndpointDisconnected(@NonNull String endpointId);
    }

    private static final class EndpointSlot {
        final String endpointId;
        final EndpointCapabilities capabilities;
        final PcmLevelMeter edgeVadMeter = new PcmLevelMeter();
        WakeupPolicy policy;
        PreRollAudioRingBuffer preRoll;
        boolean physicalVadSpeaking;
        @Nullable
        String activePhysicalVadToken;

        EndpointSlot(
                @NonNull String endpointId,
                @NonNull EndpointCapabilities capabilities,
                @NonNull WakeupPolicy policy) {
            this.endpointId = endpointId;
            this.capabilities = capabilities;
            this.policy = policy;
            this.preRoll = new PreRollAudioRingBuffer(policy.preRollMs());
        }
    }

    private final ProactivityEngine proactivityEngine;
    private final AgentClock clock;
    private final AgentLogger logger;
    private final Actions actions;
    private final Map<String, EndpointSlot> endpoints = new LinkedHashMap<>();
    private final AtomicLong openingSessionSinceMs = new AtomicLong(0L);
    private final Object detectorLock = new Object();

    private WakeupDetector detector = new ModelSemanticWakeupDetector();
    private volatile WakeupStandbyStatus standbyStatus = WakeupStandbyStatus.DORMANT;

    public WakeupEngine(
            @NonNull ProactivityEngine proactivityEngine,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @NonNull Actions actions) {
        this.proactivityEngine = Objects.requireNonNull(proactivityEngine, "proactivityEngine");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.actions = Objects.requireNonNull(actions, "actions");
    }

    public synchronized void registerEndpoint(
            @NonNull String endpointId,
            @NonNull EndpointCapabilities capabilities,
            @NonNull WakeupPolicy defaultPolicy) {
        Objects.requireNonNull(endpointId, "endpointId");
        Objects.requireNonNull(capabilities, "capabilities");
        Objects.requireNonNull(defaultPolicy, "defaultPolicy");
        endpoints.put(endpointId, new EndpointSlot(endpointId, capabilities, defaultPolicy));
        recomputeStandbyStatusLocked(actions.isGlobalEnabled());
    }

    public synchronized void unregisterEndpoint(@NonNull String endpointId) {
        endpoints.remove(endpointId);
        recomputeStandbyStatusLocked(actions.isGlobalEnabled());
    }

    public synchronized void setPolicy(@NonNull String endpointId, @NonNull WakeupPolicy policy) {
        Objects.requireNonNull(endpointId, "endpointId");
        Objects.requireNonNull(policy, "policy");
        EndpointSlot slot = endpoints.get(endpointId);
        if (slot != null) {
            slot.policy = policy;
            slot.preRoll = new PreRollAudioRingBuffer(policy.preRollMs());
            slot.edgeVadMeter.reset();
        } else {
            endpoints.put(endpointId, new EndpointSlot(endpointId, EndpointCapabilities.EXPLICIT_AUDIO_ENDPOINT, policy));
        }
        recomputeStandbyStatusLocked(actions.isGlobalEnabled());
    }

    @NonNull
    public synchronized WakeupPolicy policyFor(@NonNull String endpointId) {
        EndpointSlot slot = endpoints.get(endpointId);
        return slot != null ? slot.policy : WakeupPolicy.EXPLICIT_ONLY;
    }

    public void setDetector(@NonNull WakeupDetector detector) {
        Objects.requireNonNull(detector, "detector");
        WakeupDetector prev;
        synchronized (this) {
            prev = this.detector;
            this.detector = detector;
        }
        synchronized (detectorLock) {
            detector.reset();
            if (prev != detector) {
                prev.reset();
            }
        }
    }

    /** 响应全局总开关变更：关闭时立即清理预缓冲与唤醒守卫并回落 DORMANT。 */
    public void onGlobalEnabledChanged(boolean enabled) {
        WakeupDetector toReset;
        synchronized (this) {
            toReset = this.detector;
            if (!enabled) {
                clearOpeningSessionGuard();
                for (EndpointSlot slot : endpoints.values()) {
                    slot.physicalVadSpeaking = false;
                    slot.activePhysicalVadToken = null;
                    slot.preRoll.clear();
                    slot.edgeVadMeter.reset();
                }
                setStandbyStatusLocked(WakeupStandbyStatus.DORMANT, "global_disabled");
            } else {
                recomputeStandbyStatusLocked(true);
            }
        }
        if (!enabled) {
            synchronized (detectorLock) {
                toReset.reset();
            }
        }
    }

    /** 在会话建连失败或主动停止后释放原子建连守卫，允许后续再次触发唤醒。 */
    public void clearOpeningSessionGuard() {
        openingSessionSinceMs.set(0L);
    }

    private boolean isOpeningSessionGuarded(long nowMs) {
        long since = openingSessionSinceMs.get();
        if (since <= 0L) {
            return false;
        }
        if (nowMs - since >= OPENING_SESSION_GUARD_TIMEOUT_MS) {
            openingSessionSinceMs.compareAndSet(since, 0L);
            return false;
        }
        return true;
    }

    private boolean tryAcquireOpeningSessionGuard(long nowMs) {
        long stamp = nowMs > 0L ? nowMs : 1L;
        while (true) {
            long cur = openingSessionSinceMs.get();
            if (cur > 0L && (nowMs - cur) < OPENING_SESSION_GUARD_TIMEOUT_MS) {
                return false;
            }
            if (openingSessionSinceMs.compareAndSet(cur, stamp)) {
                return true;
            }
        }
    }

    @NonNull
    public WakeupStandbyStatus standbyStatus() {
        return standbyStatus;
    }

    public void dispatch(@NonNull EndpointTrigger trigger) {
        Objects.requireNonNull(trigger, "trigger");
        Runnable deferredAction = null;
        WakeupDetector detectorToReset = null;
        boolean globalEnabled = actions.isGlobalEnabled();

        if (trigger instanceof EndpointTrigger.SessionStart start) {
            boolean allowed;
            synchronized (this) {
                WakeupPolicy policy = policyForLocked(start.endpointId());
                allowed = policy.supports(WakeupMode.EXPLICIT_SESSION) && globalEnabled;
            }
            if (allowed) {
                actions.onExplicitSessionRequested(start.endpointId(), start.singleTurn(), start.interactiveUi());
            }
            return;
        }

        if (trigger instanceof EndpointTrigger.SessionStop stop) {
            clearOpeningSessionGuard();
            actions.onExplicitSessionStopped(stop.endpointId(), stop.reason());
            synchronized (this) {
                recomputeStandbyStatusLocked(actions.isGlobalEnabled());
            }
            return;
        }

        if (trigger instanceof EndpointTrigger.PhysicalVadActive vad) {
            boolean realtimeActive = actions.isRealtimeActive();
            synchronized (this) {
                EndpointSlot slot = endpoints.get(vad.endpointId());
                if (slot == null) {
                    return;
                }
                VadWakeupMode vadMode = slot.policy.vadWakeupMode();
                if (vadMode == VadWakeupMode.OFF || vadMode == VadWakeupMode.MODEL_ONLY || !globalEnabled) {
                    return;
                }
                if (vadMode == VadWakeupMode.PHYSICAL_ONLY) {
                    if (vad.speaking()) {
                        slot.physicalVadSpeaking = true;
                        slot.activePhysicalVadToken = vad.turnToken();
                        boolean allowEphemeral = slot.policy.allowEphemeralOnPhysicalVad();
                        deferredAction = () -> actions.onPhysicalActivityStart(
                                vad.endpointId(),
                                vad.standaloneAudio(),
                                allowEphemeral,
                                vad.turnToken());
                    } else {
                        if (!slot.physicalVadSpeaking) {
                            logger.w(TAG, "Ignored orphaned PhysicalVadActive(false) endpoint=" + vad.endpointId()
                                    + " token=" + vad.turnToken());
                            return;
                        }
                        if (slot.activePhysicalVadToken != null
                                && vad.turnToken() != null
                                && !slot.activePhysicalVadToken.equals(vad.turnToken())) {
                            logger.w(TAG, "Ignored mismatched PhysicalVadActive(false) endpoint=" + vad.endpointId()
                                    + " token=" + vad.turnToken() + " active=" + slot.activePhysicalVadToken);
                            return;
                        }
                        String commitToken = vad.turnToken() != null ? vad.turnToken() : slot.activePhysicalVadToken;
                        slot.physicalVadSpeaking = false;
                        slot.activePhysicalVadToken = null;
                        deferredAction = () -> actions.onPhysicalActivityEnd(
                                vad.endpointId(), vad.standaloneAudio(), commitToken);
                    }
                } else {
                    slot.physicalVadSpeaking = vad.speaking();
                    slot.activePhysicalVadToken = vad.speaking() ? vad.turnToken() : null;
                    if (!vad.speaking()) {
                        detectorToReset = this.detector;
                        recomputeStandbyStatusLocked(globalEnabled);
                    } else if (!realtimeActive) {
                        setStandbyStatusLocked(WakeupStandbyStatus.VERIFYING, "hybrid_vad_gate_open");
                    }
                }
            }
            if (detectorToReset != null) {
                synchronized (detectorLock) {
                    detectorToReset.reset();
                }
            }
            if (deferredAction != null) {
                deferredAction.run();
            }
            return;
        }

        if (trigger instanceof EndpointTrigger.AmbientStreamState ambient) {
            boolean allowed;
            synchronized (this) {
                WakeupPolicy policy = policyForLocked(ambient.endpointId());
                allowed = !ambient.isActive() || policy.supports(WakeupMode.PROACTIVE_AMBIENT);
            }
            if (allowed) {
                actions.onAmbientStreamChanged(ambient.endpointId(), ambient.activeModalities());
            }
            return;
        }

        if (trigger instanceof EndpointTrigger.ProactiveEvent ev) {
            boolean userBusy = actions.isUserInActiveTurn();
            ProactivityEngine.Decision decision = proactivityEngine.tryAcquire(ev.urgency(), userBusy, globalEnabled);
            if (decision instanceof ProactivityEngine.Decision.Allow) {
                actions.onProactiveEventAllowed(ev.source(), ev.payloadJson(), ev.urgency());
            } else if (decision instanceof ProactivityEngine.Decision.Suppress sup) {
                logger.i(TAG, "ProactiveEvent suppressed source=" + ev.source() + " reason=" + sup.reason());
                actions.onProactiveEventSuppressed(ev.source(), ev.payloadJson(), sup.reason());
            }
            return;
        }

        if (trigger instanceof EndpointTrigger.EndpointDisconnected disc) {
            clearOpeningSessionGuard();
            synchronized (this) {
                EndpointSlot slot = endpoints.get(disc.endpointId());
                if (slot != null) {
                    slot.physicalVadSpeaking = false;
                    slot.activePhysicalVadToken = null;
                    slot.preRoll.clear();
                    slot.edgeVadMeter.reset();
                }
                detectorToReset = this.detector;
                recomputeStandbyStatusLocked(globalEnabled);
            }
            synchronized (detectorLock) {
                detectorToReset.reset();
            }
            actions.onEndpointDisconnected(disc.endpointId());
        }
    }

    /** 两级级联唤醒漏斗（仅在无活跃实时会话时生效；ML 检测与回调完全在锁外执行）。 */
    public void feedStandbyAudio(
            @NonNull String endpointId,
            @NonNull byte[] pcm16Mono,
            int sampleRateHz) {
        if (pcm16Mono.length < 2) {
            return;
        }
        boolean globalEnabled = actions.isGlobalEnabled();
        boolean realtimeActive = actions.isRealtimeActive();
        if (!globalEnabled || realtimeActive) {
            if (realtimeActive) {
                clearOpeningSessionGuard();
            }
            return;
        }
        long nowMs = clock.nowMs();
        if (isOpeningSessionGuarded(nowMs)) {
            return;
        }

        byte[] buffered;
        int preRollMs;
        float energy;
        boolean physicalVad;
        WakeupDetector activeDetector;

        synchronized (this) {
            EndpointSlot slot = endpoints.get(endpointId);
            if (slot == null || slot.policy.vadWakeupMode() != VadWakeupMode.HYBRID_CASCADE) {
                return;
            }
            slot.preRoll.offer(pcm16Mono, sampleRateHz);

            energy = slot.edgeVadMeter.update(pcm16Mono);
            boolean l1Pass = (slot.capabilities.hardwareVad() && slot.policy.allowPhysicalVadGate())
                    ? slot.physicalVadSpeaking
                    : energy >= EDGE_VAD_SPEECH_THRESHOLD;
            if (!l1Pass) {
                if (standbyStatus == WakeupStandbyStatus.DORMANT) {
                    setStandbyStatusLocked(WakeupStandbyStatus.ARMED, "standby_audio_armed");
                }
                return;
            }

            setStandbyStatusLocked(WakeupStandbyStatus.VERIFYING, "l1_pass_verifying");
            buffered = slot.preRoll.peekAll();
            if (buffered.length == 0) {
                buffered = pcm16Mono.clone();
            }
            preRollMs = slot.policy.preRollMs();
            physicalVad = slot.physicalVadSpeaking;
            activeDetector = this.detector;
        }

        WakeupDetector.AudioSegmentWithPreRoll segment = new WakeupDetector.AudioSegmentWithPreRoll(
                buffered, sampleRateHz, preRollMs, energy);
        WakeupDetector.WakeupContext ctx = new WakeupDetector.WakeupContext(
                endpointId, null, physicalVad, nowMs);
        WakeupDetector.Verdict verdict;
        synchronized (detectorLock) {
            verdict = activeDetector.evaluate(segment, ctx);
        }

        if (verdict instanceof WakeupDetector.Verdict.Accept accept) {
            if (!tryAcquireOpeningSessionGuard(clock.nowMs())) {
                return;
            }
            synchronized (this) {
                EndpointSlot slot = endpoints.get(endpointId);
                if (slot != null) {
                    slot.physicalVadSpeaking = false;
                    slot.preRoll.clear();
                    slot.edgeVadMeter.reset();
                }
                recomputeStandbyStatusLocked(actions.isGlobalEnabled());
            }
            synchronized (detectorLock) {
                activeDetector.reset();
            }
            try {
                actions.onHybridWakeupAccepted(
                        endpointId, accept.keyword(), accept.confidence(), buffered, sampleRateHz);
            } catch (RuntimeException ex) {
                clearOpeningSessionGuard();
                throw ex;
            }
        } else if (verdict instanceof WakeupDetector.Verdict.Reject) {
            synchronized (detectorLock) {
                activeDetector.reset();
            }
            synchronized (this) {
                recomputeStandbyStatusLocked(actions.isGlobalEnabled());
            }
        }
        // Verdict.Pending / NeedMoreAudio：由于采用 peekAll() 非破坏读取，保留 preRoll 不做破坏性 drain+re-offer
    }

    @NonNull
    private WakeupPolicy policyForLocked(@NonNull String endpointId) {
        EndpointSlot slot = endpoints.get(endpointId);
        return slot != null ? slot.policy : WakeupPolicy.EXPLICIT_ONLY;
    }

    private void recomputeStandbyStatusLocked(boolean globalEnabled) {
        boolean anyHybrid = false;
        for (EndpointSlot slot : endpoints.values()) {
            if (slot.policy.supports(WakeupMode.HYBRID_VAD_WAKEUP)) {
                anyHybrid = true;
                break;
            }
        }
        setStandbyStatusLocked(
                (anyHybrid && globalEnabled) ? WakeupStandbyStatus.ARMED : WakeupStandbyStatus.DORMANT,
                "recompute_standby");
    }

    private void setStandbyStatusLocked(@NonNull WakeupStandbyStatus next, @NonNull String event) {
        WakeupStandbyStatus prev = this.standbyStatus;
        this.standbyStatus = next;
        if (prev != next) {
            logger.i(TAG, "[WakeupRouter] " + prev + " -> " + next + " | event=" + event);
        }
    }
}
