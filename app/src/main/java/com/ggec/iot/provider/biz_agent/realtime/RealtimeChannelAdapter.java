package com.ggec.iot.provider.biz_agent.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.agent.AgentRealtimeMode;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.session.AgentSessionOrchestrator;
import com.ggec.iot.domain.ai.voice.VoiceTurnPolicy;
import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.ggec.iot.domain.device.port.Subscription;
import com.ggec.iot.provider.biz_agent.catalog.AgentValueMapper;
import com.ggec.iot.provider.biz_agent.catalog.AppModelPoolAdapter;
import com.ggec.iot.provider.biz_agent.node.AgentMediaAdapter;
import com.ggec.iot.provider.biz_agent.node.ImageFramePerceptionMapper;
import com.ggec.iot.provider.biz_agent.node.SessionImageRefRegistry;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.AudioInputStream;
import com.yovo.biz_agent.api.AudioOutputSink;
import com.yovo.biz_agent.api.GovernanceApi;
import com.yovo.biz_agent.api.MediaInputSource;
import com.yovo.biz_agent.api.RealtimeChannelApi;
import com.yovo.biz_agent.api.RealtimeSessionRequest;
import com.yovo.biz_agent.api.SessionSignal;
import com.yovo.biz_agent.api.WakeupApi;
import com.yovo.biz_agent.model.media.AudioOutputProfile;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.wakeup.EndpointTrigger;
import com.yovo.biz_agent.model.wakeup.VadWakeupMode;
import com.yovo.biz_agent.model.wakeup.WakeupMode;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 实时通道薄翻译适配器（零状态机、零持久化写盘、零业务策略）：
 * 仅负责将 {@link AgentSessionOrchestrator} 发出的纯领域命令 1:1 翻译为
 * {@link RealtimeChannelApi} / {@link SessionSignal} / {@link WakeupApi} 调用。
 */
public final class RealtimeChannelAdapter implements AgentSessionOrchestrator.SessionGateway {

    private final RealtimeChannelApi realtimeApi;
    private final GovernanceApi governanceApi;
    private final WakeupApi wakeupApi;
    private final AgentMediaAdapter mediaAdapter;
    private final String primaryAgentId;
    private final SessionImageRefRegistry imageRefRegistry;
    @Nullable
    private volatile AgentSubscription wakeupSub;

    public RealtimeChannelAdapter(
            @NonNull RealtimeChannelApi realtimeApi,
            @NonNull GovernanceApi governanceApi,
            @NonNull WakeupApi wakeupApi,
            @NonNull AgentMediaAdapter mediaAdapter,
            @NonNull String primaryAgentId,
            @NonNull SessionImageRefRegistry imageRefRegistry) {
        this.realtimeApi = Objects.requireNonNull(realtimeApi, "realtimeApi");
        this.governanceApi = Objects.requireNonNull(governanceApi, "governanceApi");
        this.wakeupApi = Objects.requireNonNull(wakeupApi, "wakeupApi");
        this.mediaAdapter = Objects.requireNonNull(mediaAdapter, "mediaAdapter");
        this.primaryAgentId = Objects.requireNonNull(primaryAgentId, "primaryAgentId");
        this.imageRefRegistry = Objects.requireNonNull(imageRefRegistry, "imageRefRegistry");
    }

    public void attachWakeupCallbacks(@NonNull AgentSessionOrchestrator orchestrator) {
        Objects.requireNonNull(orchestrator, "orchestrator");
        AgentSubscription previous = wakeupSub;
        if (previous != null) {
            previous.cancel();
        }
        wakeupSub = wakeupApi.observeWakeup(new WakeupApi.WakeupListener() {
            @Override
            public void onHybridWakeupAccepted(
                    @NonNull String endpointId,
                    @Nullable String keyword,
                    float confidence,
                    @NonNull byte[] preRollPcm16,
                    int sampleRateHz) {
                orchestrator.onHybridWakeupAccepted(endpointId, preRollPcm16, sampleRateHz);
            }

            @Override
            public void onPhysicalActivityStart(
                    @NonNull String endpointId,
                    boolean standaloneAudio,
                    boolean allowEphemeral,
                    @Nullable String turnToken) {
                orchestrator.onPhysicalActivityStart(endpointId, standaloneAudio, allowEphemeral, turnToken);
            }

            @Override
            public void onPhysicalActivityEnd(
                    @NonNull String endpointId,
                    boolean standaloneAudio,
                    @Nullable String turnToken) {
                orchestrator.onPhysicalActivityEnd(endpointId, standaloneAudio, turnToken);
            }
        });
    }

    public void clear() {
        AgentSubscription sub = wakeupSub;
        wakeupSub = null;
        if (sub != null) {
            sub.cancel();
        }
    }

    @NonNull
    @Override
    public String openSession(@NonNull AgentSessionOrchestrator.OpenCommand cmd) {
        boolean usePrivate = cmd.usePrivateStream() && cmd.audioEndpoint() != null;
        AudioInputStream audioIn = usePrivate
                ? mediaAdapter.wrapEndpointAudioStream(cmd.audioEndpoint())
                : mediaAdapter.wrapPhoneMicStream();
        List<MediaInputSource> mediaSources = (cmd.attachVisual() && cmd.audioEndpoint() != null)
                ? List.of(mediaAdapter.wrapEndpointImageSource(cmd.audioEndpoint()))
                : List.of();
        AudioOutputProfile outProfile = usePrivate
                ? AudioOutputProfile.MEDIA_STREAM
                : AudioOutputProfile.VOICE_COMMUNICATION;
        AudioOutputSink sink = mediaAdapter.wrapAudioPlayback(usePrivate);
        return realtimeApi.open(new RealtimeSessionRequest(
                primaryAgentId,
                null,
                audioIn,
                mediaSources,
                sink,
                outProfile,
                AgentValueMapper.toSdkTurnPolicy(cmd.turnPolicy()),
                null,
                AgentValueMapper.toSdkMode(cmd.mode()),
                cmd.preRollPcm16(),
                cmd.sampleRateHz()));
    }

    @Override
    public void closeSession(@NonNull String sessionId) {
        realtimeApi.close(sessionId);
        imageRefRegistry.clearSession(sessionId);
    }

    @Nullable
    @Override
    public String activeRunningSessionId() {
        AgentSessionSnapshot active = governanceApi.snapshot().activeRealtimeSession();
        return (active != null && active.isRunning()) ? active.sessionId() : null;
    }

    @Nullable
    @Override
    public String activeOrLastSessionId() {
        AgentSessionSnapshot active = governanceApi.snapshot().activeRealtimeSession();
        return active != null ? active.sessionId() : null;
    }

    @Override
    public boolean isGlobalEnabled() {
        return governanceApi.isGlobalEnabled();
    }

    @Override
    public void sendSwitchMode(
            @NonNull String sessionId,
            @NonNull AgentRealtimeMode mode,
            @Nullable VoiceTurnPolicy turnPolicy) {
        realtimeApi.sendSignal(sessionId, new SessionSignal.SwitchMode(
                AgentValueMapper.toSdkMode(mode),
                turnPolicy != null ? AgentValueMapper.toSdkTurnPolicy(turnPolicy) : null));
    }

    @Override
    public void sendSetMuted(@NonNull String sessionId, boolean muted) {
        realtimeApi.sendSignal(sessionId, new SessionSignal.SetMuted(muted));
    }

    @Override
    public void sendSetPaused(@NonNull String sessionId, boolean paused) {
        realtimeApi.sendSignal(sessionId, new SessionSignal.SetPaused(paused));
    }

    @Override
    public void sendSetTurnPolicy(@NonNull String sessionId, @NonNull VoiceTurnPolicy turnPolicy) {
        realtimeApi.sendSignal(sessionId, new SessionSignal.SetTurnPolicy(
                AgentValueMapper.toSdkTurnPolicy(turnPolicy)));
    }

    @Override
    public void sendInterrupt(@NonNull String sessionId) {
        realtimeApi.sendSignal(sessionId, new SessionSignal.Interrupt());
    }

    @Override
    public void sendActivityStart(
            @NonNull String sessionId,
            @NonNull String endpointId,
            @Nullable String turnToken,
            boolean forceInterrupt) {
        realtimeApi.sendSignal(sessionId, new SessionSignal.ActivityStart(endpointId, turnToken, forceInterrupt));
    }

    @Override
    public void sendActivityEnd(
            @NonNull String sessionId,
            @NonNull String endpointId,
            @Nullable String turnToken,
            boolean autoCloseOnIdle) {
        realtimeApi.sendSignal(sessionId, new SessionSignal.ActivityEnd(
                endpointId, turnToken, null, autoCloseOnIdle));
    }

    @Override
    public void sendActivityCancel(
            @NonNull String sessionId,
            @NonNull String endpointId,
            @Nullable String turnToken) {
        realtimeApi.sendSignal(sessionId, new SessionSignal.ActivityCancel(endpointId, turnToken));
    }

    @Override
    public void sendTextContent(
            @NonNull String sessionId,
            @NonNull String endpointId,
            @NonNull String text) {
        realtimeApi.sendSignal(sessionId, new SessionSignal.SendContent(endpointId, text));
    }

    @Override
    public void sendSwitchAudioRoute(
            @NonNull String sessionId,
            @Nullable AgentEndpointPort endpoint,
            boolean usePrivateStream) {
        boolean privateActive = usePrivateStream && endpoint != null;
        AudioInputStream nextInput = privateActive
                ? mediaAdapter.wrapEndpointAudioStream(endpoint)
                : mediaAdapter.wrapPhoneMicStream();
        AudioOutputProfile nextProfile = privateActive
                ? AudioOutputProfile.MEDIA_STREAM
                : AudioOutputProfile.VOICE_COMMUNICATION;
        AudioOutputSink nextSink = mediaAdapter.wrapAudioPlayback(privateActive);
        realtimeApi.sendSignal(sessionId, new SessionSignal.SwitchAudioOutput(nextProfile, nextSink));
        realtimeApi.sendSignal(sessionId, new SessionSignal.AttachAudioStream(nextInput));
    }

    @Override
    public void sendAttachVisual(@NonNull String sessionId, @NonNull AgentEndpointPort endpoint) {
        realtimeApi.sendSignal(sessionId, new SessionSignal.AttachMediaSource(
                mediaAdapter.wrapEndpointImageSource(endpoint)));
    }

    @Override
    public void sendDetachVisual(@NonNull String sessionId, @NonNull AgentEndpointPort endpoint) {
        realtimeApi.sendSignal(sessionId, new SessionSignal.DetachMediaSource(
                ImageFramePerceptionMapper.endpointImageSourceId(endpoint)));
    }

    @Override
    public void sendSwitchModel(
            @NonNull String sessionId,
            @NonNull AiVoiceModel model,
            @NonNull String resolvedModelId) {
        realtimeApi.sendSignal(sessionId, new SessionSignal.SwitchModel(
                AppModelPoolAdapter.realtimeRef(model, resolvedModelId)));
    }

    @Override
    public void dispatchSessionStartTrigger(
            @NonNull String endpointId,
            boolean singleTurn,
            boolean hostInitiated) {
        wakeupApi.dispatchTrigger(new EndpointTrigger.SessionStart(endpointId, singleTurn, hostInitiated));
    }

    @Override
    public void dispatchSessionStopTrigger(
            @NonNull String endpointId,
            @NonNull AgentSessionOrchestrator.StopReason reason) {
        EndpointTrigger.StopReason sdkReason = reason == AgentSessionOrchestrator.StopReason.USER_REQUESTED
                ? EndpointTrigger.StopReason.USER_REQUESTED
                : EndpointTrigger.StopReason.ENDPOINT_RELEASED;
        wakeupApi.dispatchTrigger(new EndpointTrigger.SessionStop(endpointId, sdkReason));
    }

    @Override
    public void dispatchAmbientStreamTrigger(
            @NonNull String endpointId,
            boolean audioActive,
            boolean visualActive) {
        Set<MediaModality> activeModalities = EnumSet.noneOf(MediaModality.class);
        if (audioActive) {
            activeModalities.add(MediaModality.AUDIO);
        }
        if (visualActive) {
            activeModalities.add(MediaModality.IMAGE);
        }
        wakeupApi.dispatchTrigger(new EndpointTrigger.AmbientStreamState(endpointId, activeModalities));
    }

    @Override
    public void dispatchPhysicalVadTrigger(
            @NonNull String endpointId,
            boolean speaking,
            float confidence,
            boolean standaloneAudio,
            @Nullable String turnToken) {
        wakeupApi.dispatchTrigger(new EndpointTrigger.PhysicalVadActive(
                endpointId, speaking, confidence, standaloneAudio, turnToken));
    }

    @Override
    public void dispatchEndpointDisconnectedTrigger(@NonNull String endpointId) {
        wakeupApi.dispatchTrigger(new EndpointTrigger.EndpointDisconnected(endpointId));
    }

    @Override
    public boolean usesHybridCascadeWakeup(@NonNull String endpointId) {
        return wakeupApi.wakeupPolicy(endpointId).vadWakeupMode() == VadWakeupMode.HYBRID_CASCADE;
    }

    @Override
    public boolean supportsProactiveAmbientWakeup(@NonNull String endpointId) {
        return wakeupApi.wakeupPolicy(endpointId).supports(WakeupMode.PROACTIVE_AMBIENT);
    }

    @Override
    public void feedStandbyAudio(@NonNull String endpointId, @NonNull byte[] pcm16, int sampleRateHz) {
        wakeupApi.feedStandbyAudio(endpointId, pcm16, sampleRateHz);
    }

    @NonNull
    @Override
    public Subscription subscribeStandbyAudio(
            @NonNull AgentEndpointPort endpoint,
            @NonNull AgentEndpointPort.PcmConsumer consumer) {
        return mediaAdapter.attachStandbyAudioConsumer(endpoint, consumer);
    }
}
