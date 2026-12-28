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

/**
 * 离线唤醒路由器与主动性门控（极简无双向同步版）：
 * <ul>
 *   <li>仅维护离线待命态 {@link WakeupStandbyStatus}（{@code DORMANT / ARMED / VERIFYING}），
 *       单向路由，彻底隔离会话期对话态；</li>
 *   <li>会话未启动时负责 L1 物理/端侧 VAD -> Pre-roll 预缓冲 -> L2 {@link WakeupDetector} 级联唤醒；</li>
 *   <li>任何时期均透传 {@code PHYSICAL_ONLY} 物理按键活动边界（带 {@code turnToken}）与 {@link ProactivityEngine} 主动事件门控。</li>
 * </ul>
 */
public final class WakeupEngine {

    private static final String TAG = "WakeupRouter";
    private static final float EDGE_VAD_SPEECH_THRESHOLD = 0.05f;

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
    private final PcmLevelMeter edgeVadMeter = new PcmLevelMeter();

    private WakeupDetector detector = new ModelSemanticWakeupDetector();
    private WakeupStandbyStatus standbyStatus = WakeupStandbyStatus.DORMANT;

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
        recomputeStandbyStatus();
    }

    public synchronized void unregisterEndpoint(@NonNull String endpointId) {
        endpoints.remove(endpointId);
        recomputeStandbyStatus();
    }

    public synchronized void setPolicy(@NonNull String endpointId, @NonNull WakeupPolicy policy) {
        Objects.requireNonNull(endpointId, "endpointId");
        Objects.requireNonNull(policy, "policy");
        EndpointSlot slot = endpoints.get(endpointId);
        if (slot != null) {
            slot.policy = policy;
            slot.preRoll = new PreRollAudioRingBuffer(policy.preRollMs());
        } else {
            endpoints.put(endpointId, new EndpointSlot(endpointId, EndpointCapabilities.EXPLICIT_AUDIO_ENDPOINT, policy));
        }
        recomputeStandbyStatus();
    }

    @NonNull
    public synchronized WakeupPolicy policyFor(@NonNull String endpointId) {
        EndpointSlot slot = endpoints.get(endpointId);
        return slot != null ? slot.policy : WakeupPolicy.EXPLICIT_ONLY;
    }

    public synchronized void setDetector(@NonNull WakeupDetector detector) {
        this.detector = Objects.requireNonNull(detector, "detector");
        this.detector.reset();
    }

    @NonNull
    public synchronized WakeupStandbyStatus standbyStatus() {
        return standbyStatus;
    }

    public synchronized void dispatch(@NonNull EndpointTrigger trigger) {
        Objects.requireNonNull(trigger, "trigger");
        if (trigger instanceof EndpointTrigger.SessionStart start) {
            WakeupPolicy policy = policyFor(start.endpointId());
            if (!policy.supports(WakeupMode.EXPLICIT_SESSION) || !actions.isGlobalEnabled()) {
                return;
            }
            actions.onExplicitSessionRequested(start.endpointId(), start.singleTurn(), start.interactiveUi());
        } else if (trigger instanceof EndpointTrigger.SessionStop stop) {
            actions.onExplicitSessionStopped(stop.endpointId(), stop.reason());
            recomputeStandbyStatus();
        } else if (trigger instanceof EndpointTrigger.PhysicalVadActive vad) {
            EndpointSlot slot = endpoints.get(vad.endpointId());
            if (slot == null) {
                return;
            }
            VadWakeupMode vadMode = slot.policy.vadWakeupMode();
            if (vadMode == VadWakeupMode.OFF || vadMode == VadWakeupMode.MODEL_ONLY || !actions.isGlobalEnabled()) {
                return;
            }
            if (vadMode == VadWakeupMode.PHYSICAL_ONLY) {
                if (vad.speaking()) {
                    slot.physicalVadSpeaking = true;
                    slot.activePhysicalVadToken = vad.turnToken();
                    actions.onPhysicalActivityStart(
                            vad.endpointId(),
                            vad.standaloneAudio(),
                            slot.policy.allowEphemeralOnPhysicalVad(),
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
                    actions.onPhysicalActivityEnd(vad.endpointId(), vad.standaloneAudio(), commitToken);
                }
                return;
            }
            slot.physicalVadSpeaking = vad.speaking();
            slot.activePhysicalVadToken = vad.speaking() ? vad.turnToken() : null;
            if (!vad.speaking()) {
                detector.reset();
                recomputeStandbyStatus();
            } else if (!actions.isRealtimeActive()) {
                setStandbyStatus(WakeupStandbyStatus.VERIFYING, "hybrid_vad_gate_open");
            }
        } else if (trigger instanceof EndpointTrigger.AmbientStreamState ambient) {
            WakeupPolicy policy = policyFor(ambient.endpointId());
            if (ambient.isActive() && !policy.supports(WakeupMode.PROACTIVE_AMBIENT)) {
                return;
            }
            actions.onAmbientStreamChanged(ambient.endpointId(), ambient.activeModalities());
        } else if (trigger instanceof EndpointTrigger.ProactiveEvent ev) {
            ProactivityEngine.Decision decision = proactivityEngine.evaluate(
                    ev.urgency(), actions.isUserInActiveTurn(), actions.isGlobalEnabled());
            if (decision instanceof ProactivityEngine.Decision.Allow) {
                proactivityEngine.recordProactiveUtterance();
                actions.onProactiveEventAllowed(ev.source(), ev.payloadJson(), ev.urgency());
            } else if (decision instanceof ProactivityEngine.Decision.Suppress sup) {
                logger.i(TAG, "ProactiveEvent suppressed source=" + ev.source() + " reason=" + sup.reason());
                actions.onProactiveEventSuppressed(ev.source(), ev.payloadJson(), sup.reason());
            }
        } else if (trigger instanceof EndpointTrigger.EndpointDisconnected disc) {
            EndpointSlot slot = endpoints.get(disc.endpointId());
            if (slot != null) {
                slot.physicalVadSpeaking = false;
                slot.activePhysicalVadToken = null;
                slot.preRoll.clear();
            }
            detector.reset();
            actions.onEndpointDisconnected(disc.endpointId());
            recomputeStandbyStatus();
        }
    }

    /** 两级级联唤醒漏斗（仅在无活跃实时会话时生效）。 */
    public synchronized void feedStandbyAudio(
            @NonNull String endpointId,
            @NonNull byte[] pcm16Mono,
            int sampleRateHz) {
        if (!actions.isGlobalEnabled() || actions.isRealtimeActive() || pcm16Mono.length < 2) {
            return;
        }
        EndpointSlot slot = endpoints.get(endpointId);
        if (slot == null || slot.policy.vadWakeupMode() != VadWakeupMode.HYBRID_CASCADE) {
            return;
        }
        slot.preRoll.offer(pcm16Mono, sampleRateHz);

        float energy = edgeVadMeter.update(pcm16Mono);
        boolean l1Pass = (slot.capabilities.hardwareVad() && slot.policy.allowPhysicalVadGate())
                ? slot.physicalVadSpeaking
                : energy >= EDGE_VAD_SPEECH_THRESHOLD;
        if (!l1Pass) {
            if (standbyStatus == WakeupStandbyStatus.DORMANT) {
                setStandbyStatus(WakeupStandbyStatus.ARMED, "standby_audio_armed");
            }
            return;
        }

        setStandbyStatus(WakeupStandbyStatus.VERIFYING, "l1_pass_verifying");
        byte[] buffered = slot.preRoll.drainAll();
        if (buffered.length == 0) {
            buffered = pcm16Mono;
        }
        WakeupDetector.AudioSegmentWithPreRoll segment = new WakeupDetector.AudioSegmentWithPreRoll(
                buffered, sampleRateHz, slot.policy.preRollMs(), energy);
        WakeupDetector.WakeupContext ctx = new WakeupDetector.WakeupContext(
                endpointId, null, slot.physicalVadSpeaking, clock.nowMs());
        WakeupDetector.Verdict verdict = detector.evaluate(segment, ctx);

        if (verdict instanceof WakeupDetector.Verdict.Accept accept) {
            slot.physicalVadSpeaking = false;
            detector.reset();
            recomputeStandbyStatus();
            actions.onHybridWakeupAccepted(
                    endpointId, accept.keyword(), accept.confidence(), buffered, sampleRateHz);
        } else if (verdict instanceof WakeupDetector.Verdict.Reject) {
            detector.reset();
            recomputeStandbyStatus();
        } else {
            slot.preRoll.offer(buffered, sampleRateHz);
        }
    }

    private void recomputeStandbyStatus() {
        boolean anyHybrid = false;
        for (EndpointSlot slot : endpoints.values()) {
            if (slot.policy.supports(WakeupMode.HYBRID_VAD_WAKEUP)) {
                anyHybrid = true;
                break;
            }
        }
        setStandbyStatus(
                (anyHybrid && actions.isGlobalEnabled()) ? WakeupStandbyStatus.ARMED : WakeupStandbyStatus.DORMANT,
                "recompute_standby");
    }

    private void setStandbyStatus(@NonNull WakeupStandbyStatus next, @NonNull String event) {
        WakeupStandbyStatus prev = this.standbyStatus;
        this.standbyStatus = next;
        if (prev != next) {
            logger.i(TAG, "[WakeupRouter] " + prev + " -> " + next + " | event=" + event);
        }
    }
}
