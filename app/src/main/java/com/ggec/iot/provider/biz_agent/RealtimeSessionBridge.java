package com.ggec.iot.provider.biz_agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.agent.AgentRealtimeMode;
import com.ggec.iot.domain.ai.agent.AgentRealtimePort;
import com.ggec.iot.domain.ai.agent.AgentRealtimeSnapshot;
import com.ggec.iot.domain.ai.agent.DeviceSignalBridgePort;
import com.ggec.iot.domain.ai.model.AiAudioInputSource;
import com.ggec.iot.domain.ai.model.AiAudioTransportMode;
import com.ggec.iot.domain.ai.model.AiMessageTiming;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.port.AiSettingsRepository;
import com.ggec.iot.domain.ai.port.Subscription;
import com.ggec.iot.domain.ai.voice.VoiceDuplex;
import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.yovo.biz_agent.agents.yobot.YoBotAgentPlugin;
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
import com.yovo.biz_agent.model.session.AgentDuplex;
import com.yovo.biz_agent.model.session.AgentRuntimeSnapshot;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.session.SessionPhase;
import com.yovo.biz_agent.model.wakeup.EndpointTrigger;
import com.yovo.biz_agent.model.wakeup.VadWakeupMode;
import com.yovo.biz_agent.model.wakeup.WakeupMode;

import java.util.EnumSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 包私有实时会话与通用终端数据源协作者（零硬件私有协议耦合、单轨统一 YoBot Personal Agent）：
 * <ul>
 *   <li>通过 {@code stateLock} 串行保护 {@link SessionOwnership} 与 {@code trackedSessionId}，
 *       彻底消除 {@code realtimeApi.open()} 异步建连窗口期内 {@code CommitAudio / Cancel / SetMuted} 被静默丢弃的竞态；</li>
 *   <li>端到端透传物理 VAD {@code turnToken} 关联令牌，确保冷启动与热连即时消息精准匹配回合边界；</li>
 *   <li>严格遵循 {@link WakeupApi#wakeupPolicy}，杜绝与 {@code WakeupEngine} 的双头控制分歧。</li>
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
    private final AgentControlBridge controlBridge;
    private final List<AgentEndpointPort> endpoints;
    private final AgentSubscription wakeupSub;

    private final CopyOnWriteArrayList<Consumer<AgentRealtimeSnapshot>> observers = new CopyOnWriteArrayList<>();
    private final Object stateLock = new Object();

    private volatile AgentRealtimeSnapshot latestSnapshot = AgentRealtimeSnapshot.INITIAL;
    @Nullable
    private volatile AgentEndpointPort activeAmbientEndpoint;
    @Nullable
    private volatile com.ggec.iot.domain.device.port.Subscription standbyVadAudioSub;
    @Nullable
    private volatile String trackedSessionId;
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
            @NonNull AgentControlBridge controlBridge,
            @NonNull List<AgentEndpointPort> endpoints) {
        this.realtimeApi = Objects.requireNonNull(realtimeApi, "realtimeApi");
        this.governanceApi = Objects.requireNonNull(governanceApi, "governanceApi");
        this.wakeupApi = Objects.requireNonNull(wakeupApi, "wakeupApi");
        this.settingsRepository = Objects.requireNonNull(settingsRepository, "settingsRepository");
        this.mediaBridge = Objects.requireNonNull(mediaBridge, "mediaBridge");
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
            public void onPhysicalActivityStart(
                    @NonNull String endpointId,
                    boolean standaloneAudio,
                    boolean allowEphemeral,
                    @Nullable String turnToken) {
                handlePhysicalActivityStart(endpointId, standaloneAudio, allowEphemeral, turnToken);
            }

            @Override
            public void onPhysicalActivityEnd(
                    @NonNull String endpointId,
                    boolean standaloneAudio,
                    @Nullable String turnToken) {
                handlePhysicalActivityEnd(endpointId, standaloneAudio, turnToken);
            }
        });
    }

    void onRuntimeSnapshot(@NonNull AgentRuntimeSnapshot raw) {
        AgentRealtimeSnapshot mapped = AgentValueMapper.mapRealtimeSnapshot(raw);
        latestSnapshot = mapped;

        boolean shouldStopPrivateEndpoint = false;
        synchronized (stateLock) {
            AgentSessionSnapshot active = raw.activeRealtimeSession();
            boolean currentlyActive = active != null && active.isRunning();
            boolean failed = active != null && active.sessionPhase() == SessionPhase.STANDBY && active.error() != null;

            if (currentlyActive) {
                // 仅当未跟踪任何会话或与已跟踪会话一致时刷新（不回滚刚刚预分配的新会话 ID）
                if (trackedSessionId == null || trackedSessionId.equals(active.sessionId())) {
                    trackedSessionId = active.sessionId();
                    sessionObservedActive = true;
                }
            } else if (failed && (trackedSessionId == null || trackedSessionId.equals(active.sessionId()))) {
                sessionObservedActive = false;
                trackedSessionId = null;
                SessionOwnership prevOwner = ownership;
                if (prevOwner != SessionOwnership.DEVICE_AMBIENT) {
                    ownership = SessionOwnership.NONE;
                    shouldStopPrivateEndpoint = true;
                }
            } else if (active == null && sessionObservedActive) {
                sessionObservedActive = false;
                trackedSessionId = null;
                SessionOwnership prevOwner = ownership;
                if (prevOwner != SessionOwnership.DEVICE_AMBIENT) {
                    ownership = SessionOwnership.NONE;
                    if (prevOwner == SessionOwnership.HOST_CALL
                            || prevOwner == SessionOwnership.DEVICE_SINGLE_TURN) {
                        shouldStopPrivateEndpoint = true;
                    }
                }
            }
        }

        if (shouldStopPrivateEndpoint) {
            AgentEndpointPort privateEndpoint = findConnectedPrivateStreamEndpoint();
            if (privateEndpoint != null) {
                privateEndpoint.stopMediaStream();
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
        synchronized (stateLock) {
            trackedSessionId = null;
            ownership = SessionOwnership.NONE;
            sessionObservedActive = false;
            fullScreenCallAttached = false;
        }
    }

    @Override
    public void openOrAttachVoiceCall(@NonNull VoiceDuplex duplex) {
        synchronized (stateLock) {
            fullScreenCallAttached = true;
            AgentEndpointPort primary = resolvePrimaryConnectedEndpoint();
            AgentEndpointPort.DispatchProfile profile = primary != null
                    ? primary.dispatchProfile()
                    : AgentEndpointPort.DispatchProfile.DIRECT_CALL;
            boolean wearableProfile = profile.retainAmbientOnUiRelease();
            RealtimeSessionMode configuredMode = configuredSessionMode(wearableProfile);

            String existingSid = resolveRunningSessionIdLocked();
            if (existingSid != null) {
                if (wearableProfile && primary != null) {
                    activeAmbientEndpoint = primary;
                }
                if (ownership == SessionOwnership.DEVICE_SINGLE_TURN) {
                    ownership = wearableProfile
                            ? SessionOwnership.DEVICE_AMBIENT
                            : SessionOwnership.HOST_CALL;
                }
                // 严格以用户当前配置的「AI 消息时机」与双工制式对齐活会话（零断连原地切换）
                realtimeApi.sendSignal(existingSid, new SessionSignal.SwitchMode(
                        configuredMode, AgentValueMapper.toSdkDuplex(duplex)));
                wakeupApi.dispatchTrigger(new EndpointTrigger.SessionStart(LOCAL_UI_ENDPOINT_ID, false, true));
                return;
            }

            AgentEndpointPort privateEndpoint = findConnectedPrivateStreamEndpoint();
            boolean usePrivateStream = privateEndpoint != null
                    && selectedInputSource == AiAudioInputSource.BLUETOOTH_DEVICE;
            AudioInputStream audioIn = usePrivateStream
                    ? mediaBridge.wrapEndpointAudioStream(privateEndpoint)
                    : mediaBridge.wrapPhoneMicStream();
            List<MediaInputSource> mediaSources = (privateEndpoint != null && privateEndpoint.isVisualStreamActive())
                    ? List.of(mediaBridge.wrapEndpointImageSource(privateEndpoint)) : List.of();

            if (wearableProfile && primary != null) {
                activeAmbientEndpoint = primary;
                ownership = SessionOwnership.DEVICE_AMBIENT;
            } else {
                activeAmbientEndpoint = null;
                ownership = SessionOwnership.HOST_CALL;
            }
            sessionObservedActive = false;
            if (privateEndpoint != null && usePrivateStream && !privateEndpoint.isAmbientStreamActive()) {
                privateEndpoint.startMediaStream();
            }
            AudioOutputProfile outProfile = usePrivateStream
                    ? AudioOutputProfile.MEDIA_STREAM
                    : AudioOutputProfile.VOICE_COMMUNICATION;
            AudioOutputSink sink = mediaBridge.wrapAudioPlayback(usePrivateStream);
            trackedSessionId = realtimeApi.open(new RealtimeSessionRequest(
                    YoBotAgentPlugin.AGENT_ID,
                    null,
                    audioIn,
                    mediaSources,
                    sink,
                    outProfile,
                    AgentValueMapper.toSdkDuplex(duplex),
                    null,
                    configuredMode,
                    null,
                    16_000));
        }
        wakeupApi.dispatchTrigger(new EndpointTrigger.SessionStart(LOCAL_UI_ENDPOINT_ID, false, true));
    }

    @Override
    public void releaseVoiceCallUi() {
        String activeSid;
        boolean retainAmbient;
        synchronized (stateLock) {
            fullScreenCallAttached = false;
            activeSid = resolveRunningSessionIdLocked();
            if (activeSid == null) {
                return;
            }
            AgentEndpointPort ambientEp = activeAmbientEndpoint != null
                    ? activeAmbientEndpoint
                    : resolvePrimaryConnectedEndpoint();
            retainAmbient = ambientEp != null
                    && ambientEp.isConnected()
                    && ambientEp.dispatchProfile().retainAmbientOnUiRelease();
            if (retainAmbient) {
                activeAmbientEndpoint = ambientEp;
                ownership = SessionOwnership.DEVICE_AMBIENT;
            }
        }
        if (retainAmbient) {
            // 穿戴终端退出通话页退回悬浮球：保持用户所选的「AI 消息时机」（默认触摸时，或主动陪伴），
            // 不再强行覆盖为主动陪伴。
            RealtimeSessionMode backgroundMode = configuredSessionMode(true);
            if (backgroundMode == RealtimeSessionMode.INTERACTIVE_CALL) {
                backgroundMode = RealtimeSessionMode.TOUCH_TO_TALK;
            }
            realtimeApi.sendSignal(activeSid, new SessionSignal.SwitchMode(backgroundMode, null));
        } else {
            hangUpVoiceCall();
        }
    }

    @Override
    public void hangUpVoiceCall() {
        String closingSid;
        synchronized (stateLock) {
            fullScreenCallAttached = false;
            sessionObservedActive = false;
            activeAmbientEndpoint = null;
            ownership = SessionOwnership.NONE;
            closingSid = resolveActiveOrTrackedSessionIdLocked();
            trackedSessionId = null;
        }
        wakeupApi.dispatchTrigger(new EndpointTrigger.SessionStop(
                LOCAL_UI_ENDPOINT_ID, EndpointTrigger.StopReason.USER_REQUESTED));
        if (closingSid != null) {
            realtimeApi.close(closingSid);
        }
        // 显式挂断彻底结束会话：同步停止已连接终端的私有媒体流，杜绝挂断后 BLE AV 流泄漏。
        AgentEndpointPort privateEndpoint = findConnectedPrivateStreamEndpoint();
        if (privateEndpoint != null) {
            privateEndpoint.stopMediaStream();
        }
    }

    @Override
    public void setVoiceMuted(boolean muted) {
        sendSignal(new SessionSignal.SetMuted(muted));
    }

    @Override
    public void setVoicePaused(boolean paused) {
        sendSignal(new SessionSignal.SetPaused(paused));
    }

    @Override
    public void setVoiceDuplex(@NonNull VoiceDuplex duplex) {
        Objects.requireNonNull(duplex, "duplex");
        try {
            settingsRepository.update(
                    cur -> cur.withVoice(cur.voice().withDefaultDuplex(duplex)));
        } catch (RuntimeException ignored) {
        }
        sendSignal(new SessionSignal.SetDuplex(AgentValueMapper.toSdkDuplex(duplex)));
    }

    @Override
    public void setMessageTiming(@NonNull AiMessageTiming timing) {
        Objects.requireNonNull(timing, "timing");
        sendSignal(new SessionSignal.SwitchMode(toSdkMode(timing.toRealtimeMode()), null));
    }

    @Override
    public void interruptVoice() {
        sendSignal(new SessionSignal.Interrupt());
    }

    @Override
    public void commitVoiceTurn() {
        sendSignal(new SessionSignal.ActivityEnd(LOCAL_UI_ENDPOINT_ID, null, null, false));
    }

    @Override
    public void beginInstantMessage() {
        sendSignal(new SessionSignal.ActivityStart(LOCAL_UI_ENDPOINT_ID, null, true));
    }

    @Override
    public void commitInstantMessage() {
        sendSignal(new SessionSignal.ActivityEnd(LOCAL_UI_ENDPOINT_ID, null, null, false));
    }

    @Override
    public void cancelInstantMessage() {
        sendSignal(new SessionSignal.ActivityCancel(LOCAL_UI_ENDPOINT_ID, null));
    }

    @Override
    public void sendVoiceText(@NonNull String text) {
        sendSignal(new SessionSignal.SendContent(LOCAL_UI_ENDPOINT_ID, text));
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
            synchronized (stateLock) {
                if (ownership == SessionOwnership.NONE) {
                    ownership = SessionOwnership.HOST_CALL;
                }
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
        controlBridge.notifyDeviceSwitchAvailabilityChanged();
        if (event instanceof AgentEndpointPort.EndpointEvent.AmbientStreamChanged av) {
            Set<MediaModality> activeModalities = EnumSet.noneOf(MediaModality.class);
            if (av.audioActive()) {
                activeModalities.add(MediaModality.AUDIO);
            }
            if (av.visualActive()) {
                activeModalities.add(MediaModality.IMAGE);
            }
            wakeupApi.dispatchTrigger(new EndpointTrigger.AmbientStreamState(
                    endpoint.endpointId(), activeModalities));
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
                    endpoint.endpointId(), vad.speaking(), vad.confidence(), vad.standaloneAudio(), vad.turnToken()));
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
        if (!endpoint.dispatchProfile().proactiveAmbientWakeup()) {
            return;
        }
        if (active && !wakeupApi.wakeupPolicy(endpoint.endpointId()).supports(WakeupMode.PROACTIVE_AMBIENT)) {
            return;
        }
        synchronized (stateLock) {
            if (active) {
                // 若已有活跃会话（如 App 点击进入主动陪伴并拉起了外设 AV 流，或单轮 Q&A 期间开启了滑盖/AV 流），
                // 不重开会话；若原会话为单轮 Q&A 则平滑升级为持久外设会话（取消自动关闭），并动态挂载/卸载视觉帧。
                String existingSid = resolveRunningSessionIdLocked();
                if (existingSid != null) {
                    activeAmbientEndpoint = endpoint;
                    if (ownership == SessionOwnership.DEVICE_SINGLE_TURN) {
                        ownership = SessionOwnership.DEVICE_AMBIENT;
                        realtimeApi.sendSignal(existingSid, new SessionSignal.SwitchMode(
                                configuredSessionMode(true), null));
                    }
                    if (hasVideo) {
                        realtimeApi.sendSignal(existingSid, new SessionSignal.AttachMediaSource(
                                mediaBridge.wrapEndpointImageSource(endpoint)));
                    } else {
                        realtimeApi.sendSignal(existingSid, new SessionSignal.DetachMediaSource(
                                AgentMediaBridge.endpointImageSourceId(endpoint)));
                    }
                    return;
                }
                activeAmbientEndpoint = endpoint;
                ownership = SessionOwnership.DEVICE_AMBIENT;
                if (!governanceApi.isGlobalEnabled()) {
                    return;
                }
                sessionObservedActive = false;
                List<MediaInputSource> mediaSources = hasVideo
                        ? List.of(mediaBridge.wrapEndpointImageSource(endpoint)) : List.of();
                RealtimeSessionMode wearableMode = configuredSessionMode(true);
                trackedSessionId = realtimeApi.open(new RealtimeSessionRequest(
                        YoBotAgentPlugin.AGENT_ID,
                        null,
                        mediaBridge.wrapEndpointAudioStream(endpoint),
                        mediaSources,
                        mediaBridge.wrapAudioPlayback(true),
                        AudioOutputProfile.MEDIA_STREAM,
                        configuredInteractiveDuplex(),
                        null,
                        wearableMode,
                        null,
                        16_000));
            } else {
                if (activeAmbientEndpoint == endpoint) {
                    activeAmbientEndpoint = null;
                }
                if (!fullScreenCallAttached) {
                    ownership = SessionOwnership.NONE;
                    sessionObservedActive = false;
                    String closingSid = resolveActiveOrTrackedSessionIdLocked();
                    trackedSessionId = null;
                    if (closingSid != null) {
                        realtimeApi.close(closingSid);
                    }
                } else {
                    String sid = resolveRunningSessionIdLocked();
                    if (sid != null) {
                        realtimeApi.sendSignal(sid, new SessionSignal.DetachMediaSource(
                                AgentMediaBridge.endpointImageSourceId(endpoint)));
                    }
                }
            }
        }
    }

    private void handleExplicitSessionStart(@NonNull AgentEndpointPort endpoint, boolean singleTurn) {
        if (!governanceApi.isGlobalEnabled()) {
            return;
        }
        synchronized (stateLock) {
            String existingSid = resolveRunningSessionIdLocked();
            if (existingSid != null) {
                realtimeApi.sendSignal(existingSid, new SessionSignal.ActivityStart(endpoint.endpointId(), null, true));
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
            sessionObservedActive = false;
            trackedSessionId = realtimeApi.open(new RealtimeSessionRequest(
                    YoBotAgentPlugin.AGENT_ID,
                    null,
                    audioIn,
                    List.of(),
                    mediaBridge.wrapAudioPlayback(usePrivate),
                    profile,
                    singleTurn ? AgentDuplex.HALF_DUPLEX : configuredInteractiveDuplex(),
                    null,
                    mode,
                    null,
                    16_000));
        }
    }

    private void handleExplicitSessionStop() {
        boolean shouldAutoClose;
        String sid;
        synchronized (stateLock) {
            shouldAutoClose = ownership == SessionOwnership.DEVICE_SINGLE_TURN && !fullScreenCallAttached;
            sid = resolveRunningSessionIdLocked();
        }
        if (sid != null) {
            realtimeApi.sendSignal(sid, new SessionSignal.ActivityEnd(LOCAL_UI_ENDPOINT_ID, null, null, shouldAutoClose));
        }
    }

    private void handleEndpointDisconnected(@NonNull AgentEndpointPort endpoint) {
        String closingSid = null;
        synchronized (stateLock) {
            if (activeAmbientEndpoint == endpoint) {
                activeAmbientEndpoint = null;
            }
            if (ownership != SessionOwnership.HOST_CALL) {
                ownership = SessionOwnership.NONE;
            }
            if (!fullScreenCallAttached) {
                sessionObservedActive = false;
                closingSid = resolveActiveOrTrackedSessionIdLocked();
                trackedSessionId = null;
            }
        }
        if (closingSid != null) {
            realtimeApi.close(closingSid);
        }
    }

    private void sendSignal(@NonNull SessionSignal signal) {
        String sid;
        synchronized (stateLock) {
            sid = resolveActiveOrTrackedSessionIdLocked();
        }
        if (sid != null) {
            realtimeApi.sendSignal(sid, signal);
        }
    }

    @Nullable
    private String resolveRunningSessionIdLocked() {
        if (trackedSessionId != null) {
            return trackedSessionId;
        }
        AgentSessionSnapshot active = governanceApi.snapshot().activeRealtimeSession();
        if (active != null && active.isRunning()) {
            trackedSessionId = active.sessionId();
            return trackedSessionId;
        }
        return null;
    }

    @Nullable
    private String resolveActiveOrTrackedSessionIdLocked() {
        if (trackedSessionId != null) {
            return trackedSessionId;
        }
        AgentSessionSnapshot active = governanceApi.snapshot().activeRealtimeSession();
        return active != null ? active.sessionId() : null;
    }

    private void startStandbyVadFeed(@NonNull AgentEndpointPort endpoint) {
        synchronized (stateLock) {
            if (resolveRunningSessionIdLocked() != null) {
                return;
            }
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

    private void handlePhysicalActivityStart(
            @NonNull String endpointId,
            boolean standaloneAudio,
            boolean allowEphemeral,
            @Nullable String turnToken) {
        if (!governanceApi.isGlobalEnabled()) {
            return;
        }
        AgentEndpointPort endpoint = findEndpointById(endpointId);
        synchronized (stateLock) {
            String existingSid = resolveRunningSessionIdLocked();
            if (existingSid != null) {
                realtimeApi.sendSignal(existingSid, new SessionSignal.ActivityStart(endpointId, turnToken, true));
                return;
            }
            if (!allowEphemeral || endpoint == null) {
                return;
            }
            boolean usePrivate = endpoint.audioTransportMode() == AiAudioTransportMode.DEVICE_PRIVATE_STREAM;
            AudioInputStream audioIn = usePrivate
                    ? mediaBridge.wrapEndpointAudioStream(endpoint)
                    : mediaBridge.wrapPhoneMicStream();
            AudioOutputProfile profile = usePrivate
                    ? AudioOutputProfile.MEDIA_STREAM
                    : AudioOutputProfile.VOICE_COMMUNICATION;
            ownership = SessionOwnership.DEVICE_SINGLE_TURN;
            sessionObservedActive = false;
            String newSid = realtimeApi.open(new RealtimeSessionRequest(
                    YoBotAgentPlugin.AGENT_ID,
                    null,
                    audioIn,
                    List.of(),
                    mediaBridge.wrapAudioPlayback(usePrivate),
                    profile,
                    AgentDuplex.HALF_DUPLEX,
                    null,
                    RealtimeSessionMode.SINGLE_TURN_QA,
                    null,
                    16_000));
            trackedSessionId = newSid;
            realtimeApi.sendSignal(newSid, new SessionSignal.ActivityStart(endpointId, turnToken, true));
        }
    }

    private void handlePhysicalActivityEnd(
            @NonNull String endpointId,
            boolean standaloneAudio,
            @Nullable String turnToken) {
        boolean shouldAutoClose;
        String sid;
        synchronized (stateLock) {
            shouldAutoClose = ownership == SessionOwnership.DEVICE_SINGLE_TURN && !fullScreenCallAttached;
            sid = resolveActiveOrTrackedSessionIdLocked();
        }
        if (sid != null) {
            realtimeApi.sendSignal(sid, new SessionSignal.ActivityEnd(endpointId, turnToken, null, shouldAutoClose));
        }
    }

    private void handleHybridWakeupAccepted(
            @NonNull String endpointId,
            @NonNull byte[] preRollPcm16,
            int sampleRateHz) {
        stopStandbyVadFeed();
        if (!governanceApi.isGlobalEnabled()) {
            return;
        }
        AgentEndpointPort endpoint = findEndpointById(endpointId);
        synchronized (stateLock) {
            String existingSid = resolveRunningSessionIdLocked();
            if (existingSid != null) {
                realtimeApi.sendSignal(existingSid, new SessionSignal.ActivityStart(endpointId, null, true));
                return;
            }
            boolean usePrivate = endpoint != null
                    && endpoint.audioTransportMode() == AiAudioTransportMode.DEVICE_PRIVATE_STREAM;
            AudioInputStream audioIn = usePrivate
                    ? mediaBridge.wrapEndpointAudioStream(endpoint)
                    : mediaBridge.wrapPhoneMicStream();
            List<MediaInputSource> mediaSources = (endpoint != null && endpoint.isVisualStreamActive())
                    ? List.of(mediaBridge.wrapEndpointImageSource(endpoint)) : List.of();
            AudioOutputProfile profile = usePrivate
                    ? AudioOutputProfile.MEDIA_STREAM
                    : AudioOutputProfile.VOICE_COMMUNICATION;
            ownership = SessionOwnership.HOST_CALL;
            sessionObservedActive = false;
            trackedSessionId = realtimeApi.open(new RealtimeSessionRequest(
                    YoBotAgentPlugin.AGENT_ID,
                    null,
                    audioIn,
                    mediaSources,
                    mediaBridge.wrapAudioPlayback(usePrivate),
                    profile,
                    configuredInteractiveDuplex(),
                    null,
                    RealtimeSessionMode.INTERACTIVE_CALL,
                    preRollPcm16,
                    sampleRateHz));
        }
    }

    @NonNull
    private AgentDuplex configuredInteractiveDuplex() {
        try {
            AiSettings loaded = settingsRepository.load();
            if (loaded != null) {
                return AgentValueMapper.toSdkDuplex(loaded.voice().defaultDuplex());
            }
        } catch (RuntimeException ignored) {
        }
        return AgentValueMapper.toSdkDuplex(VoiceDuplex.defaultMode());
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
    private AgentEndpointPort resolvePrimaryConnectedEndpoint() {
        AgentEndpointPort fallback = null;
        for (AgentEndpointPort endpoint : endpoints) {
            if (!endpoint.isConnected()) {
                continue;
            }
            if (endpoint.dispatchProfile().proactiveAmbientWakeup()
                    || endpoint.audioTransportMode() == AiAudioTransportMode.DEVICE_PRIVATE_STREAM) {
                return endpoint;
            }
            if (fallback == null) {
                fallback = endpoint;
            }
        }
        return fallback;
    }

    @NonNull
    private RealtimeSessionMode configuredSessionMode(boolean wearableProfile) {
        try {
            AiSettings loaded = settingsRepository.load();
            if (loaded != null) {
                return toSdkMode(loaded.voice().messageTimingForWearable(wearableProfile).toRealtimeMode());
            }
        } catch (RuntimeException ignored) {
        }
        return wearableProfile
                ? RealtimeSessionMode.TOUCH_TO_TALK
                : RealtimeSessionMode.INTERACTIVE_CALL;
    }

    @NonNull
    private static RealtimeSessionMode toSdkMode(@NonNull AgentRealtimeMode mode) {
        return switch (mode) {
            case TOUCH_TO_TALK -> RealtimeSessionMode.TOUCH_TO_TALK;
            case AMBIENT_COMPANION -> RealtimeSessionMode.AMBIENT_COMPANION;
            case SINGLE_TURN_QA -> RealtimeSessionMode.SINGLE_TURN_QA;
            case INTERACTIVE_CALL -> RealtimeSessionMode.INTERACTIVE_CALL;
        };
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
