package com.yovo.biz_agent.internal.kernel.wakeup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.kernel.pipeline.PcmLevelMeter;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.model.wakeup.EndpointCapabilities;
import com.yovo.biz_agent.model.wakeup.EndpointTrigger;
import com.yovo.biz_agent.model.wakeup.VadWakeupMode;
import com.yovo.biz_agent.model.wakeup.WakeupMode;
import com.yovo.biz_agent.model.wakeup.WakeupPolicy;
import com.yovo.biz_agent.model.wakeup.WakeupState;
import com.yovo.biz_agent.spi.WakeupDetector;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * 平台级统一多模式唤醒引擎（纯 Java 21，零硬件/零特定 Agent 耦合）：
 * <ul>
 *   <li>支持 {@link WakeupMode#EXPLICIT_SESSION}、{@link WakeupMode#HYBRID_VAD_WAKEUP}、
 *       {@link WakeupMode#PROACTIVE_AMBIENT} 三种正交唤醒策略按终端自由组合；</li>
 *   <li>实现 L1 物理/端侧 VAD -> Pre-roll 环形预缓冲 -> L2 可插拔 {@link WakeupDetector} 两级级联漏斗；</li>
 *   <li>接入 {@link ProactivityEngine} 管控主动事件与陪伴流的发言时机。</li>
 * </ul>
 */
public final class WakeupEngine {

    private static final String TAG = "WakeupEngine";
    private static final float EDGE_VAD_SPEECH_THRESHOLD = 0.05f;

    public interface Actions {
        boolean isGlobalEnabled();

        boolean isRealtimeActive();

        void onExplicitSessionRequested(@NonNull String endpointId, boolean singleTurn, boolean interactiveUi);

        void onExplicitSessionStopped(@NonNull String endpointId, @NonNull EndpointTrigger.StopReason reason);

        void onHybridWakeupAccepted(
                @NonNull String endpointId,
                @Nullable String keyword,
                float confidence,
                @NonNull byte[] preRollPcm16,
                int sampleRateHz);

        default void onPhysicalVadInstantBegin(
                @NonNull String endpointId,
                boolean standaloneAudio,
                boolean allowEphemeral) {
        }

        default void onPhysicalVadInstantCommit(
                @NonNull String endpointId,
                boolean standaloneAudio) {
        }

        void onAmbientStreamChanged(@NonNull String endpointId, boolean audioActive, boolean visualActive);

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
    private WakeupState state = WakeupState.DORMANT;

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
        recomputeIdleState();
    }

    public synchronized void unregisterEndpoint(@NonNull String endpointId) {
        endpoints.remove(endpointId);
        recomputeIdleState();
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
        recomputeIdleState();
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
    public synchronized WakeupState state() {
        return state;
    }

    public synchronized void syncDialogState(boolean activeDialog, boolean observing) {
        if (activeDialog) {
            state = WakeupState.ACTIVE_DIALOG;
        } else if (observing) {
            state = WakeupState.OBSERVING;
        } else {
            recomputeIdleState();
        }
    }

    public synchronized void dispatch(@NonNull EndpointTrigger trigger) {
        Objects.requireNonNull(trigger, "trigger");
        if (trigger instanceof EndpointTrigger.SessionStart start) {
            WakeupPolicy policy = policyFor(start.endpointId());
            if (!policy.supports(WakeupMode.EXPLICIT_SESSION)) {
                logger.w(TAG, "Ignored SessionStart: EXPLICIT_SESSION disabled for " + start.endpointId());
                return;
            }
            if (!actions.isGlobalEnabled()) {
                logger.w(TAG, "Ignored SessionStart: global AI disabled");
                return;
            }
            state = WakeupState.ACTIVE_DIALOG;
            actions.onExplicitSessionRequested(start.endpointId(), start.singleTurn(), start.interactiveUi());
        } else if (trigger instanceof EndpointTrigger.SessionStop stop) {
            actions.onExplicitSessionStopped(stop.endpointId(), stop.reason());
            recomputeIdleState();
        } else if (trigger instanceof EndpointTrigger.PhysicalVadActive vad) {
            EndpointSlot slot = endpoints.get(vad.endpointId());
            if (slot == null) {
                return;
            }
            VadWakeupMode vadMode = slot.policy.vadWakeupMode();
            if (vadMode == VadWakeupMode.OFF || vadMode == VadWakeupMode.MODEL_ONLY) {
                return;
            }
            if (!actions.isGlobalEnabled()) {
                return;
            }
            slot.physicalVadSpeaking = vad.speaking();
            if (vadMode == VadWakeupMode.PHYSICAL_ONLY) {
                // 单一物理 VAD（或主动陪伴 + 物理 VAD 正交）：跳过模型 VAD，直接提升为高优用户即时消息信号
                if (vad.speaking()) {
                    state = WakeupState.ACTIVE_DIALOG;
                    actions.onPhysicalVadInstantBegin(
                            vad.endpointId(),
                            vad.standaloneAudio(),
                            slot.policy.allowEphemeralOnPhysicalVad());
                } else {
                    actions.onPhysicalVadInstantCommit(vad.endpointId(), vad.standaloneAudio());
                    recomputeIdleState();
                }
                return;
            }
            // HYBRID_CASCADE：L1 物理 VAD 开闸 -> L2 WakeupDetector 模型二次确认
            if (!vad.speaking()) {
                detector.reset();
                if (state == WakeupState.VERIFYING_WAKEUP) {
                    state = WakeupState.ARMED_STANDBY;
                }
            } else if (state == WakeupState.ARMED_STANDBY || state == WakeupState.DORMANT) {
                state = WakeupState.VERIFYING_WAKEUP;
            }
        } else if (trigger instanceof EndpointTrigger.AmbientStreamState ambient) {
            WakeupPolicy policy = policyFor(ambient.endpointId());
            if (ambient.audioActive() && !policy.supports(WakeupMode.PROACTIVE_AMBIENT)) {
                logger.i(TAG, "Ambient stream active on " + ambient.endpointId()
                        + " but PROACTIVE_AMBIENT disabled; keeping standby");
                recomputeIdleState();
                return;
            }
            if (ambient.audioActive()) {
                state = actions.isRealtimeActive() ? WakeupState.ACTIVE_DIALOG : WakeupState.OBSERVING;
            } else {
                recomputeIdleState();
            }
            actions.onAmbientStreamChanged(ambient.endpointId(), ambient.audioActive(), ambient.visualActive());
        } else if (trigger instanceof EndpointTrigger.ProactiveEvent ev) {
            ProactivityEngine.Decision decision = proactivityEngine.evaluate(
                    ev.urgency(), actions.isRealtimeActive(), actions.isGlobalEnabled());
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
                slot.preRoll.clear();
            }
            detector.reset();
            actions.onEndpointDisconnected(disc.endpointId());
            recomputeIdleState();
        }
    }

    /**
     * 两级级联漏斗入口：
     * L1（物理 VAD 或端侧能量门控）-> Pre-roll 环形缓冲 -> L2（可插拔 WakeupDetector SPI）。
     */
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
        boolean l1Pass;
        if (slot.capabilities.hardwareVad() && slot.policy.allowPhysicalVadGate()) {
            l1Pass = slot.physicalVadSpeaking;
        } else {
            l1Pass = energy >= EDGE_VAD_SPEECH_THRESHOLD;
        }
        if (!l1Pass) {
            if (state == WakeupState.DORMANT) {
                state = WakeupState.ARMED_STANDBY;
            }
            return;
        }

        state = WakeupState.VERIFYING_WAKEUP;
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
            state = WakeupState.ACTIVE_DIALOG;
            slot.physicalVadSpeaking = false;
            detector.reset();
            actions.onHybridWakeupAccepted(
                    endpointId, accept.keyword(), accept.confidence(), buffered, sampleRateHz);
        } else if (verdict instanceof WakeupDetector.Verdict.Reject) {
            state = WakeupState.ARMED_STANDBY;
            detector.reset();
        } else {
            // Verdict.Continue: 保留该段以供后续帧继续判定
            slot.preRoll.offer(buffered, sampleRateHz);
        }
    }

    private void recomputeIdleState() {
        if (actions.isRealtimeActive()) {
            state = WakeupState.ACTIVE_DIALOG;
            return;
        }
        boolean anyHybrid = false;
        for (EndpointSlot slot : endpoints.values()) {
            if (slot.policy.supports(WakeupMode.HYBRID_VAD_WAKEUP)) {
                anyHybrid = true;
                break;
            }
        }
        state = (anyHybrid && actions.isGlobalEnabled()) ? WakeupState.ARMED_STANDBY : WakeupState.DORMANT;
    }
}
