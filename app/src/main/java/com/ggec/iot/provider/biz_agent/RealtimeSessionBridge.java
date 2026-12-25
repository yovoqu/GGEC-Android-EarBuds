package com.ggec.iot.provider.biz_agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.agent.AgentRealtimePort;
import com.ggec.iot.domain.ai.agent.AgentRealtimeSnapshot;
import com.ggec.iot.domain.ai.agent.DeviceSignalBridgePort;
import com.ggec.iot.domain.ai.model.AiAudioInputSource;
import com.ggec.iot.domain.ai.model.AiAudioTransportMode;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.port.AiSettingsRepository;
import com.ggec.iot.domain.ai.port.Subscription;
import com.ggec.iot.domain.ai.voice.VoiceDuplex;
import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.yovo.biz_agent.agents.lingmou.LingmouAgentPlugin;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.AudioInputStream;
import com.yovo.biz_agent.api.AudioOutputSink;
import com.yovo.biz_agent.api.GovernanceApi;
import com.yovo.biz_agent.api.InstantMessageSignal;
import com.yovo.biz_agent.api.RealtimeChannelApi;
import com.yovo.biz_agent.api.RealtimeSessionRequest;
import com.yovo.biz_agent.api.SessionSignal;
import com.yovo.biz_agent.api.VisualInputStream;
import com.yovo.biz_agent.api.WakeupApi;
import com.yovo.biz_agent.model.media.AudioOutputProfile;
import com.yovo.biz_agent.model.session.AgentDuplex;
import com.yovo.biz_agent.model.session.AgentLifecycleState;
import com.yovo.biz_agent.model.session.AgentRuntimeSnapshot;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.wakeup.EndpointTrigger;
import com.yovo.biz_agent.model.wakeup.VadWakeupMode;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 包私有实时会话与通用终端数据源协作者（彻底零硬件私有协议耦合、单轨统一灵眸 Agent）：
 * <ul>
 *   <li>使用单一 {@link SessionOwnership} 状态替代原先多个零散布尔旗标；</li>
 *   <li>全屏通话、外设主动陪伴、单轮短问答均统一运行在 {@link LingmouAgentPlugin} 上，
 *       通过 {@link SessionSignal.SwitchMode} 原地零断连切换模式（零双 Agent 通道竞争）。</li>
 * </ul>
 */
final class RealtimeSessionBridge implements AgentRealtimePort, DeviceSignalBridgePort {

    private static final String LOCAL_UI_ENDPOINT_ID = "endpoint.local_phone";

    private enum SessionOwnership {
        NONE,
        HOST_CALL,
        DEVICE_AMBIENT,
        DEVICE_SINGLE_TURN
    }

    private final RealtimeChannelApi realtimeApi;
    private final GovernanceApi governanceApi;
    private final WakeupApi wakeupApi;
    private final AiSettingsRepository settingsRepository;
    private final AgentMediaBridge mediaBridge;
    private final DeviceToolRegistrar toolRegistrar;
    private final AgentControlBridge controlBridge;
    private final List<AgentEndpointPort> endpoints;
    private final AgentSubscription wakeupSub;

    private final CopyOnWriteArrayList<Consumer<AgentRealtimeSnapshot>> observers = new CopyOnWriteArrayList<>();
    private volatile AgentRealtimeSnapshot latestSnapshot = AgentRealtimeSnapshot.INITIAL;
    @Nullable
    private volatile AgentEndpointPort activeAmbientEndpoint;
    @Nullable
    private volatile com.ggec.iot.domain.device.port.Subscription standbyVadAudioSub;
    private volatile SessionOwnership ownership = SessionOwnership.NONE;
    private volatile boolean sessionObservedActive;
    private volatile boolean fullScreenCallAttached;
    private volatile AiAudioInputSource selectedInputSource = AiAudioInputSource.BLUETOOTH_DEVICE;

    RealtimeSessionBridge(
            @NonNull RealtimeChannelApi realtimeApi,
            @NonNull GovernanceApi governanceApi,
            @NonNull WakeupApi wakeupApi,
            @NonNull AiSettingsRepository settingsRepository,
            @NonNull AgentMediaBridge mediaBridge,
            @NonNull DeviceToolRegistrar toolRegistrar,
            @NonNull AgentControlBridge controlBridge,
            @NonNull List<AgentEndpointPort> endpoints) {
        this.realtimeApi = Objects.requireNonNull(realtimeApi, "realtimeApi");
        this.governanceApi = Objects.requireNonNull(governanceApi, "governanceApi");
        this.wakeupApi = Objects.requireNonNull(wakeupApi, "wakeupApi");
        this.settingsRepository = Objects.requireNonNull(settingsRepository, "settingsRepository");
        this.mediaBridge = Objects.requireNonNull(mediaBridge, "mediaBridge");
        this.toolRegistrar = Objects.requireNonNull(toolRegistrar, "toolRegistrar");
        this.controlBridge = Objects.requireNonNull(controlBridge, "controlBridge");
        this.endpoints = List.copyOf(Objects.requireNonNull(endpoints, "endpoints"));
        this.wakeupSub = this.wakeupApi.observeWakeup(new WakeupApi.WakeupListener() {
            @Override
            public void onHybridWakeupAccepted(
                    @NonNull String endpointId,
                    @Nullable String keyword,
                    float confidence,
                    @NonNull byte[] preRollPcm16,
                    int sampleRateHz) {
                handleHybridWakeupAccepted(endpointId, preRollPcm16, sampleRateHz);
            }

            @Override
            public void onPhysicalVadInstantBegin(
                    @NonNull String endpointId,
                    boolean standaloneAudio,
                    boolean allowEphemeral) {
                handlePhysicalVadInstantBegin(endpointId, standaloneAudio, allowEphemeral);
            }

            @Override
            public void onPhysicalVadInstantCommit(
                    @NonNull String endpointId,
                    boolean standaloneAudio) {
                handlePhysicalVadInstantCommit(endpointId, standaloneAudio);
            }
        });
    }

    void onRuntimeSnapshot(@NonNull AgentRuntimeSnapshot raw) {
        AgentRealtimeSnapshot mapped = AgentValueMapper.mapRealtimeSnapshot(raw);
        latestSnapshot = mapped;
        boolean currentlyActive = raw.activeRealtimeSession() != null
                && raw.activeRealtimeSession().isRunning();
        boolean failed = raw.activeRealtimeSession() != null
                && raw.activeRealtimeSession().lifecycle() == AgentLifecycleState.FAILED;
        if (currentlyActive) {
            sessionObservedActive = true;
        } else if (failed || (raw.activeRealtimeSession() == null && sessionObservedActive)) {
            sessionObservedActive = false;
            SessionOwnership prevOwner = ownership;
            if (prevOwner != SessionOwnership.DEVICE_AMBIENT) {
                ownership = SessionOwnership.NONE;
                if (failed || prevOwner == SessionOwnership.HOST_CALL || prevOwner == SessionOwnership.DEVICE_SINGLE_TURN) {
                    AgentEndpointPort privateEndpoint = findConnectedPrivateStreamEndpoint();
                    if (privateEndpoint != null) {
                        privateEndpoint.stopMediaStream();
                    }
                }
            }
        }
        for (Consumer<AgentRealtimeSnapshot> obs : observers) {
            obs.accept(mapped);
        }
    }

    void clear() {
        wakeupSub.cancel();
        stopStandbyVadFeed();
        observers.clear();
        toolRegistrar.clear();
    }

    @Override
    public void openOrAttachVoiceCall(@NonNull VoiceDuplex duplex) {
        fullScreenCallAttached = true;

        AgentRuntimeSnapshot raw = governanceApi.snapshot();
        if (raw.activeRealtimeSession() != null && raw.activeRealtimeSession().isRunning()) {
            // 若当前是从外设持续主动陪伴流点进通话页（DEVICE_AMBIENT），保持主动陪伴（静默聆听/视觉感知），
            // 绝不撕毁主动陪伴模式；用户可随时按住中央 AI 形象发送强制打断即时消息。
            if (ownership != SessionOwnership.DEVICE_AMBIENT) {
                sendSignal(new SessionSignal.SwitchMode(
                        RealtimeSessionMode.INTERACTIVE_CALL,
                        AgentValueMapper.toSdkDuplex(duplex)));
            }
            wakeupApi.dispatchTrigger(new EndpointTrigger.SessionStart(LOCAL_UI_ENDPOINT_ID, false, true));
            return;
        }
        AgentEndpointPort privateEndpoint = findConnectedPrivateStreamEndpoint();
        boolean usePrivateStream = privateEndpoint != null
                && selectedInputSource == AiAudioInputSource.BLUETOOTH_DEVICE;
        AudioInputStream audioIn = usePrivateStream
                ? mediaBridge.wrapEndpointAudioStream(privateEndpoint)
                : mediaBridge.wrapPhoneMicStream();
        VisualInputStream visualIn = (privateEndpoint != null && privateEndpoint.isVisualStreamActive())
                ? mediaBridge.wrapEndpointVisualStream(privateEndpoint) : null;
        ownership = SessionOwnership.HOST_CALL;
        if (privateEndpoint != null) {
            toolRegistrar.bindToolsFor(privateEndpoint);
            if (usePrivateStream && !privateEndpoint.isAmbientStreamActive()) {
                privateEndpoint.startMediaStream();
            }
        }
        AudioOutputProfile profile = usePrivateStream
                ? AudioOutputProfile.MEDIA_STREAM
                : AudioOutputProfile.VOICE_COMMUNICATION;
        AudioOutputSink sink = mediaBridge.wrapAudioPlayback(usePrivateStream);
        realtimeApi.open(new RealtimeSessionRequest(
                LingmouAgentPlugin.AGENT_ID,
                null,
                audioIn,
                visualIn,
                sink,
                profile,
                AgentValueMapper.toSdkDuplex(duplex),
                null,
                RealtimeSessionMode.INTERACTIVE_CALL,
                null,
                16_000));
        wakeupApi.dispatchTrigger(new EndpointTrigger.SessionStart(LOCAL_UI_ENDPOINT_ID, false, true));
    }

    @Override
    public void releaseVoiceCallUi() {
        fullScreenCallAttached = false;
        AgentRuntimeSnapshot raw = governanceApi.snapshot();
        if (raw.activeRealtimeSession() == null || !raw.activeRealtimeSession().isRunning()) {
            return;
        }
        if (ownership == SessionOwnership.DEVICE_AMBIENT
                && activeAmbientEndpoint != null
                && activeAmbientEndpoint.isConnected()) {
            // 退出全屏通话页时，外设持续陪伴流原地无感切回 AMBIENT_COMPANION（静默聆听）
            sendSignal(new SessionSignal.SwitchMode(
                    RealtimeSessionMode.AMBIENT_COMPANION,
                    AgentDuplex.HALF_DUPLEX));
        } else {
            hangUpVoiceCall();
        }
    }

    @Override
    public void hangUpVoiceCall() {
        fullScreenCallAttached = false;
        sessionObservedActive = false;
        SessionOwnership prevOwner = ownership;
        ownership = SessionOwnership.NONE;
        wakeupApi.dispatchTrigger(new EndpointTrigger.SessionStop(
                LOCAL_UI_ENDPOINT_ID, EndpointTrigger.StopReason.USER_REQUESTED));
        AgentRuntimeSnapshot raw = governanceApi.snapshot();
        if (raw.activeRealtimeSession() != null) {
            realtimeApi.close(raw.activeRealtimeSession().sessionId());
        }
        AgentEndpointPort privateEndpoint = findConnectedPrivateStreamEndpoint();
        if (privateEndpoint != null && prevOwner != SessionOwnership.DEVICE_AMBIENT) {
            privateEndpoint.stopMediaStream();
        }
    }

    @Override
    public void setVoiceMuted(boolean muted) {
        sendSignal(new SessionSignal.SetMuted(muted));
    }

    @Override
    public void setVoiceDuplex(@NonNull VoiceDuplex duplex) {
        sendSignal(new SessionSignal.SetDuplex(AgentValueMapper.toSdkDuplex(duplex)));
    }

    @Override
    public void interruptVoice() {
        sendSignal(new SessionSignal.Interrupt());
    }

    @Override
    public void commitVoiceTurn() {
        sendSignal(new SessionSignal.CommitTurn(null));
    }

    @Override
    public void beginInstantMessage() {
        sendSignal(new SessionSignal.InstantMessage(
                new InstantMessageSignal.BeginAudio(LOCAL_UI_ENDPOINT_ID, InstantMessageSignal.Priority.HIGH_INTERRUPT)));
    }

    @Override
    public void commitInstantMessage() {
        sendSignal(new SessionSignal.InstantMessage(
                new InstantMessageSignal.CommitAudio(LOCAL_UI_ENDPOINT_ID, null, false)));
    }

    @Override
    public void cancelInstantMessage() {
        sendSignal(new SessionSignal.InstantMessage(
                new InstantMessageSignal.Cancel(LOCAL_UI_ENDPOINT_ID)));
    }

    @Override
    public void sendVoiceText(@NonNull String text) {
        sendSignal(new SessionSignal.InstantMessage(
                new InstantMessageSignal.SubmitText(LOCAL_UI_ENDPOINT_ID, text)));
    }

    @Override
    public void setAudioInputSource(@NonNull AiAudioInputSource source) {
        selectedInputSource = source;
        if (source == AiAudioInputSource.MUTED) {
            setVoiceMuted(true);
            return;
        }
        setVoiceMuted(false);
        AgentEndpointPort privateEndpoint = findConnectedPrivateStreamEndpoint();
        boolean usePrivateStream = source == AiAudioInputSource.BLUETOOTH_DEVICE && privateEndpoint != null;
        if (usePrivateStream && !privateEndpoint.isAmbientStreamActive()) {
            if (ownership == SessionOwnership.NONE) {
                ownership = SessionOwnership.HOST_CALL;
            }
            privateEndpoint.startMediaStream();
        }
        AudioInputStream nextInput = usePrivateStream
                ? mediaBridge.wrapEndpointAudioStream(privateEndpoint)
                : mediaBridge.wrapPhoneMicStream();
        AudioOutputProfile nextProfile = usePrivateStream
                ? AudioOutputProfile.MEDIA_STREAM
                : AudioOutputProfile.VOICE_COMMUNICATION;
        AudioOutputSink nextSink = mediaBridge.wrapAudioPlayback(usePrivateStream);
        sendSignal(new SessionSignal.SwitchAudioOutput(nextProfile, nextSink));
        sendSignal(new SessionSignal.AttachAudioStream(nextInput));
    }

    @Override
    public void switchVoiceModel(@NonNull AiVoiceModel model) {
        Objects.requireNonNull(model, "model");
        AiSettings updated = AiSettings.EMPTY;
        try {
            AiSettings next = settingsRepository.update(
                    cur -> cur.withVoice(cur.voice().withModel(model)));
            if (next != null) {
                updated = next;
            }
        } catch (RuntimeException ignored) {
        }
        String resolvedModelId = updated.voice().resolvedRealtimeModel();
        sendSignal(new SessionSignal.SwitchModel(AppModelPoolAdapter.realtimeRef(model, resolvedModelId)));
    }

    @Override
    public boolean canUseExternalDeviceAudio() {
        return findConnectedPrivateStreamEndpoint() != null;
    }

    @NonNull
    @Override
    public AgentRealtimeSnapshot realtimeSnapshot() {
        return latestSnapshot;
    }

    @NonNull
    @Override
    public Subscription observeRealtime(@NonNull Consumer<AgentRealtimeSnapshot> observer) {
        Objects.requireNonNull(observer, "observer");
        observers.addIfAbsent(observer);
        observer.accept(latestSnapshot);
        return () -> observers.remove(observer);
    }

    // ---- DeviceSignalBridgePort（完全基于设备无关 AgentEndpointPort.EndpointEvent） ----

    @Override
    public void onEndpointEvent(
            @NonNull AgentEndpointPort endpoint,
            @NonNull AgentEndpointPort.EndpointEvent event) {
        if (event instanceof AgentEndpointPort.EndpointEvent.AmbientStreamChanged av) {
            wakeupApi.dispatchTrigger(new EndpointTrigger.AmbientStreamState(
                    endpoint.endpointId(), av.audioActive(), av.visualActive()));
            handleAmbientStream(endpoint, av.audioActive(), av.visualActive());
        } else if (event instanceof AgentEndpointPort.EndpointEvent.SessionStartRequested start) {
            wakeupApi.dispatchTrigger(new EndpointTrigger.SessionStart(
                    endpoint.endpointId(), start.singleTurn(), false));
            handleExplicitSessionStart(endpoint, start.singleTurn());
        } else if (event instanceof AgentEndpointPort.EndpointEvent.SessionStopRequested) {
            wakeupApi.dispatchTrigger(new EndpointTrigger.SessionStop(
                    endpoint.endpointId(), EndpointTrigger.StopReason.ENDPOINT_RELEASED));
            handleExplicitSessionStop();
        } else if (event instanceof AgentEndpointPort.EndpointEvent.PhysicalVadChanged vad) {
            wakeupApi.dispatchTrigger(new EndpointTrigger.PhysicalVadActive(
                    endpoint.endpointId(), vad.speaking(), vad.confidence(), vad.standaloneAudio()));
            // 仅在 HYBRID_CASCADE 模式下需要向待命唤醒检测器馈送 Pre-roll 音频；
            // PHYSICAL_ONLY 已由 WakeupEngine 直接路由至 onPhysicalVadInstantBegin/Commit。
            if (wakeupApi.wakeupPolicy(endpoint.endpointId()).vadWakeupMode() == VadWakeupMode.HYBRID_CASCADE) {
                if (vad.speaking()) {
                    startStandbyVadFeed(endpoint);
                } else {
                    stopStandbyVadFeed();
                }
            }
        } else if (event instanceof AgentEndpointPort.EndpointEvent.GlobalAiEnableSynced enable) {
            controlBridge.syncGlobalEnabledFromEndpoint(enable.enabled());
        } else if (event instanceof AgentEndpointPort.EndpointEvent.Disconnected) {
            wakeupApi.dispatchTrigger(new EndpointTrigger.EndpointDisconnected(endpoint.endpointId()));
            handleEndpointDisconnected(endpoint);
        }
    }

    private void handleAmbientStream(
            @NonNull AgentEndpointPort endpoint,
            boolean active,
            boolean hasVideo) {
        if (!endpoint.supportsContinuousAmbientStream()) {
            return;
        }
        if (active) {
            toolRegistrar.bindToolsFor(endpoint);
            // 若本次流是由宿主 App 通话主动拉起（HOST_CALL），不视为设备侧主动陪伴流，仅动态挂载/卸载视觉帧。
            if (ownership == SessionOwnership.HOST_CALL || fullScreenCallAttached) {
                if (hasVideo) {
                    sendSignal(new SessionSignal.AttachVisualStream(mediaBridge.wrapEndpointVisualStream(endpoint)));
                } else {
                    sendSignal(new SessionSignal.DetachVisualStream(endpoint.endpointId() + ":visual"));
                }
                return;
            }
            activeAmbientEndpoint = endpoint;
            ownership = SessionOwnership.DEVICE_AMBIENT;
            if (!governanceApi.isGlobalEnabled()) {
                return;
            }
            AgentRuntimeSnapshot raw = governanceApi.snapshot();
            if (raw.activeRealtimeSession() != null && raw.activeRealtimeSession().isRunning()) {
                if (hasVideo) {
                    sendSignal(new SessionSignal.AttachVisualStream(mediaBridge.wrapEndpointVisualStream(endpoint)));
                } else {
                    sendSignal(new SessionSignal.DetachVisualStream(endpoint.endpointId() + ":visual"));
                }
                return;
            }
            realtimeApi.open(new RealtimeSessionRequest(
                    LingmouAgentPlugin.AGENT_ID,
                    null,
                    mediaBridge.wrapEndpointAudioStream(endpoint),
                    hasVideo ? mediaBridge.wrapEndpointVisualStream(endpoint) : null,
                    mediaBridge.wrapAudioPlayback(true),
                    AudioOutputProfile.MEDIA_STREAM,
                    AgentDuplex.HALF_DUPLEX,
                    null,
                    RealtimeSessionMode.AMBIENT_COMPANION,
                    null,
                    16_000));
        } else {
            if (activeAmbientEndpoint == endpoint) {
                activeAmbientEndpoint = null;
            }
            if (!fullScreenCallAttached) {
                ownership = SessionOwnership.NONE;
                AgentRuntimeSnapshot raw = governanceApi.snapshot();
                if (raw.activeRealtimeSession() != null) {
                    realtimeApi.close(raw.activeRealtimeSession().sessionId());
                }
            } else {
                sendSignal(new SessionSignal.DetachVisualStream(endpoint.endpointId() + ":visual"));
            }
        }
    }

    private void handleExplicitSessionStart(@NonNull AgentEndpointPort endpoint, boolean singleTurn) {
        if (!governanceApi.isGlobalEnabled()) {
            return;
        }
        toolRegistrar.bindToolsFor(endpoint);
        AgentRuntimeSnapshot raw = governanceApi.snapshot();
        if (raw.activeRealtimeSession() != null && raw.activeRealtimeSession().isRunning()) {
            sendSignal(new SessionSignal.BeginExplicitTurn());
            return;
        }
        boolean usePrivate = endpoint.audioTransportMode() == AiAudioTransportMode.DEVICE_PRIVATE_STREAM;
        AudioInputStream audioIn = usePrivate
                ? mediaBridge.wrapEndpointAudioStream(endpoint)
                : mediaBridge.wrapPhoneMicStream();
        AudioOutputProfile profile = usePrivate
                ? AudioOutputProfile.MEDIA_STREAM
                : AudioOutputProfile.VOICE_COMMUNICATION;
        RealtimeSessionMode mode = singleTurn
                ? RealtimeSessionMode.SINGLE_TURN_QA
                : RealtimeSessionMode.INTERACTIVE_CALL;
        ownership = singleTurn ? SessionOwnership.DEVICE_SINGLE_TURN : SessionOwnership.HOST_CALL;
        realtimeApi.open(new RealtimeSessionRequest(
                LingmouAgentPlugin.AGENT_ID,
                null,
                audioIn,
                null,
                mediaBridge.wrapAudioPlayback(usePrivate),
                profile,
                singleTurn ? AgentDuplex.HALF_DUPLEX : AgentDuplex.FULL_DUPLEX,
                null,
                mode,
                null,
                16_000));
    }

    private void handleExplicitSessionStop() {
        boolean shouldAutoClose = ownership == SessionOwnership.DEVICE_SINGLE_TURN && !fullScreenCallAttached;
        sendSignal(new SessionSignal.EndExplicitTurn(shouldAutoClose));
    }

    private void handleEndpointDisconnected(@NonNull AgentEndpointPort endpoint) {
        if (activeAmbientEndpoint == endpoint) {
            activeAmbientEndpoint = null;
        }
        if (ownership != SessionOwnership.HOST_CALL) {
            ownership = SessionOwnership.NONE;
        }
        toolRegistrar.clear();
        AgentRuntimeSnapshot raw = governanceApi.snapshot();
        if (raw.activeRealtimeSession() != null && !fullScreenCallAttached) {
            realtimeApi.close(raw.activeRealtimeSession().sessionId());
        }
    }

    private void sendSignal(@NonNull SessionSignal signal) {
        AgentRuntimeSnapshot raw = governanceApi.snapshot();
        if (raw.activeRealtimeSession() != null) {
            realtimeApi.sendSignal(raw.activeRealtimeSession().sessionId(), signal);
        }
    }

    private void startStandbyVadFeed(@NonNull AgentEndpointPort endpoint) {
        AgentRuntimeSnapshot raw = governanceApi.snapshot();
        if (raw.activeRealtimeSession() != null && raw.activeRealtimeSession().isRunning()) {
            return;
        }
        stopStandbyVadFeed();
        if (endpoint.audioTransportMode() == AiAudioTransportMode.DEVICE_PRIVATE_STREAM) {
            standbyVadAudioSub = endpoint.subscribeAudioStream((pcm, rate) ->
                    wakeupApi.feedStandbyAudio(endpoint.endpointId(), pcm, rate));
        }
    }

    private void stopStandbyVadFeed() {
        com.ggec.iot.domain.device.port.Subscription sub = standbyVadAudioSub;
        standbyVadAudioSub = null;
        if (sub != null) {
            sub.unsubscribe();
        }
    }

    private void handlePhysicalVadInstantBegin(
            @NonNull String endpointId,
            boolean standaloneAudio,
            boolean allowEphemeral) {
        if (!governanceApi.isGlobalEnabled()) {
            return;
        }
        AgentEndpointPort endpoint = findEndpointById(endpointId);
        if (endpoint != null) {
            toolRegistrar.bindToolsFor(endpoint);
        }
        AgentRuntimeSnapshot raw = governanceApi.snapshot();
        if (raw.activeRealtimeSession() != null && raw.activeRealtimeSession().isRunning()) {
            // 云端流已在运行（如持续主动陪伴流或全屏通话）：直接发送强制打断即时消息开始信号
            sendSignal(new SessionSignal.InstantMessage(
                    new InstantMessageSignal.BeginAudio(endpointId, InstantMessageSignal.Priority.HIGH_INTERRUPT)));
            return;
        }
        if (!allowEphemeral || endpoint == null) {
            return;
        }
        // 云端流未运行（如空闲/本地录音态）且终端策略允许按需临时拉起：启动单轮云端流并进入即时消息采集
        boolean usePrivate = endpoint.audioTransportMode() == AiAudioTransportMode.DEVICE_PRIVATE_STREAM;
        AudioInputStream audioIn = usePrivate
                ? mediaBridge.wrapEndpointAudioStream(endpoint)
                : mediaBridge.wrapPhoneMicStream();
        AudioOutputProfile profile = usePrivate
                ? AudioOutputProfile.MEDIA_STREAM
                : AudioOutputProfile.VOICE_COMMUNICATION;
        ownership = SessionOwnership.DEVICE_SINGLE_TURN;
        realtimeApi.open(new RealtimeSessionRequest(
                LingmouAgentPlugin.AGENT_ID,
                null,
                audioIn,
                null,
                mediaBridge.wrapAudioPlayback(usePrivate),
                profile,
                AgentDuplex.HALF_DUPLEX,
                null,
                RealtimeSessionMode.SINGLE_TURN_QA,
                null,
                16_000));
    }

    private void handlePhysicalVadInstantCommit(
            @NonNull String endpointId,
            boolean standaloneAudio) {
        boolean shouldAutoClose = ownership == SessionOwnership.DEVICE_SINGLE_TURN && !fullScreenCallAttached;
        sendSignal(new SessionSignal.InstantMessage(
                new InstantMessageSignal.CommitAudio(endpointId, null, shouldAutoClose)));
    }

    private void handleHybridWakeupAccepted(
            @NonNull String endpointId,
            @NonNull byte[] preRollPcm16,
            int sampleRateHz) {
        stopStandbyVadFeed();
        if (!governanceApi.isGlobalEnabled()) {
            return;
        }
        AgentRuntimeSnapshot raw = governanceApi.snapshot();
        if (raw.activeRealtimeSession() != null && raw.activeRealtimeSession().isRunning()) {
            sendSignal(new SessionSignal.BeginExplicitTurn());
            return;
        }
        AgentEndpointPort endpoint = findEndpointById(endpointId);
        boolean usePrivate = endpoint != null
                && endpoint.audioTransportMode() == AiAudioTransportMode.DEVICE_PRIVATE_STREAM;
        if (endpoint != null) {
            toolRegistrar.bindToolsFor(endpoint);
        }
        AudioInputStream audioIn = usePrivate
                ? mediaBridge.wrapEndpointAudioStream(endpoint)
                : mediaBridge.wrapPhoneMicStream();
        VisualInputStream visualIn = (endpoint != null && endpoint.isVisualStreamActive())
                ? mediaBridge.wrapEndpointVisualStream(endpoint) : null;
        AudioOutputProfile profile = usePrivate
                ? AudioOutputProfile.MEDIA_STREAM
                : AudioOutputProfile.VOICE_COMMUNICATION;
        ownership = SessionOwnership.HOST_CALL;
        realtimeApi.open(new RealtimeSessionRequest(
                LingmouAgentPlugin.AGENT_ID,
                null,
                audioIn,
                visualIn,
                mediaBridge.wrapAudioPlayback(usePrivate),
                profile,
                AgentDuplex.FULL_DUPLEX,
                null,
                RealtimeSessionMode.INTERACTIVE_CALL,
                preRollPcm16,
                sampleRateHz));
    }

    @Nullable
    private AgentEndpointPort findEndpointById(@NonNull String endpointId) {
        for (AgentEndpointPort endpoint : endpoints) {
            if (endpointId.equals(endpoint.endpointId())) {
                return endpoint;
            }
        }
        return null;
    }

    @Nullable
    private AgentEndpointPort findConnectedPrivateStreamEndpoint() {
        for (AgentEndpointPort endpoint : endpoints) {
            if (endpoint.isConnected()
                    && endpoint.audioTransportMode() == AiAudioTransportMode.DEVICE_PRIVATE_STREAM) {
                return endpoint;
            }
        }
        return null;
    }
}
