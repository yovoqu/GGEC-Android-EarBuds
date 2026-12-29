package com.ggec.iot.domain.ai.session;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.agent.AgentRealtimeMode;
import com.ggec.iot.domain.ai.agent.AgentRealtimePort;
import com.ggec.iot.domain.ai.agent.AgentRealtimeSnapshot;
import com.ggec.iot.domain.ai.agent.AgentRealtimeView;
import com.ggec.iot.domain.ai.agent.DeviceSignalBridgePort;
import com.ggec.iot.domain.ai.model.AiAudioInputSource;
import com.ggec.iot.domain.ai.model.AiAudioTransportMode;
import com.ggec.iot.domain.ai.model.AiMessageTiming;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.port.Subscription;
import com.ggec.iot.domain.ai.voice.VoiceDuplex;
import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.ggec.iot.domain.diagnostics.AppLog;

import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * 纯 Java 实时会话编排器（Domain 层唯一会话所有权与状态机真源，零 Android / SDK 依赖）：
 * <ul>
 *   <li>集中维护 {@link SessionOwnership}、{@code trackedSessionId}、{@code fullScreenCallAttached}、
 *       {@code selectedInputSource} 与多节点联邦 {@link DeviceNodeFederation}；</li>
 *   <li>会话关闭或失败时（包括 {@link SessionOwnership#DEVICE_AMBIENT}）确定性重置所有权并释放外设媒体流；</li>
 *   <li>切换输入源回 {@link AiAudioInputSource#PHONE_MIC} 时主动停止原外设私有媒体流，杜绝 BLE 流泄漏；</li>
 *   <li>{@code ActivityEnd} 严格透传发起端 {@code endpointId} 与 {@code turnToken}；</li>
 *   <li>持久化副作用（默认双工模式 / 语音模型选择）经由回调向外发出，Provider 层保持零写盘纯翻译。</li>
 * </ul>
 */
public final class AgentSessionOrchestrator implements AgentRealtimePort, DeviceSignalBridgePort {

    public static final String LOCAL_UI_ENDPOINT_ID = DeviceNodeFederation.LOCAL_PHONE_ENDPOINT_ID;

    public enum SessionOwnership {
        NONE,
        HOST_CALL,
        DEVICE_AMBIENT,
        DEVICE_SINGLE_TURN
    }

    public enum StopReason {
        USER_REQUESTED,
        ENDPOINT_RELEASED
    }

    /** 实时会话打开命令（纯领域值对象）。 */
    public record OpenCommand(
            @Nullable AgentEndpointPort audioEndpoint,
            boolean usePrivateStream,
            boolean attachVisual,
            @NonNull VoiceDuplex duplex,
            @NonNull AgentRealtimeMode mode,
            @Nullable byte[] preRollPcm16,
            int sampleRateHz) {

        public OpenCommand {
            Objects.requireNonNull(duplex, "duplex");
            Objects.requireNonNull(mode, "mode");
        }
    }

    /**
     * 薄通道执行端口：由 {@code provider/biz_agent/realtime/RealtimeChannelAdapter} 实现，
     * 仅负责将编排命令 1:1 翻译为 SDK 调用，不包含任何状态机或业务决策。
     */
    public interface SessionGateway {

        @NonNull
        String openSession(@NonNull OpenCommand command);

        void closeSession(@NonNull String sessionId);

        @Nullable
        String activeRunningSessionId();

        @Nullable
        String activeOrLastSessionId();

        boolean isGlobalEnabled();

        void sendSwitchMode(
                @NonNull String sessionId,
                @NonNull AgentRealtimeMode mode,
                @Nullable VoiceDuplex duplex);

        void sendSetMuted(@NonNull String sessionId, boolean muted);

        void sendSetPaused(@NonNull String sessionId, boolean paused);

        void sendSetDuplex(@NonNull String sessionId, @NonNull VoiceDuplex duplex);

        void sendInterrupt(@NonNull String sessionId);

        void sendActivityStart(
                @NonNull String sessionId,
                @NonNull String endpointId,
                @Nullable String turnToken,
                boolean forceInterrupt);

        void sendActivityEnd(
                @NonNull String sessionId,
                @NonNull String endpointId,
                @Nullable String turnToken,
                boolean autoCloseOnIdle);

        void sendActivityCancel(
                @NonNull String sessionId,
                @NonNull String endpointId,
                @Nullable String turnToken);

        void sendTextContent(
                @NonNull String sessionId,
                @NonNull String endpointId,
                @NonNull String text);

        void sendSwitchAudioRoute(
                @NonNull String sessionId,
                @Nullable AgentEndpointPort endpoint,
                boolean usePrivateStream);

        void sendAttachVisual(@NonNull String sessionId, @NonNull AgentEndpointPort endpoint);

        void sendDetachVisual(@NonNull String sessionId, @NonNull AgentEndpointPort endpoint);

        void sendSwitchModel(
                @NonNull String sessionId,
                @NonNull AiVoiceModel model,
                @NonNull String resolvedModelId);

        void dispatchSessionStartTrigger(
                @NonNull String endpointId,
                boolean singleTurn,
                boolean hostInitiated);

        void dispatchSessionStopTrigger(@NonNull String endpointId, @NonNull StopReason reason);

        void dispatchAmbientStreamTrigger(
                @NonNull String endpointId,
                boolean audioActive,
                boolean visualActive);

        void dispatchPhysicalVadTrigger(
                @NonNull String endpointId,
                boolean speaking,
                float confidence,
                boolean standaloneAudio,
                @Nullable String turnToken);

        void dispatchEndpointDisconnectedTrigger(@NonNull String endpointId);

        boolean usesHybridCascadeWakeup(@NonNull String endpointId);

        boolean supportsProactiveAmbientWakeup(@NonNull String endpointId);

        void feedStandbyAudio(@NonNull String endpointId, @NonNull byte[] pcm16, int sampleRateHz);
    }

    /** 宿主策略与持久化副作用回调（由 wiring 注入至 Domain UseCase / Repository）。 */
    public interface HostCallbacks {
        void onPersistDefaultDuplex(@NonNull VoiceDuplex duplex);

        @NonNull
        String onPersistVoiceModel(@NonNull AiVoiceModel model);

        void onDeviceAvailabilityChanged();

        void onGlobalEnabledSyncedFromEndpoint(boolean enabled);
    }

    private final DeviceNodeFederation federation;
    private final SessionGateway gateway;
    private final Supplier<AiSettings> settingsSupplier;
    private final HostCallbacks callbacks;

    private final CopyOnWriteArrayList<Consumer<AgentRealtimeSnapshot>> observers = new CopyOnWriteArrayList<>();
    private final Object stateLock = new Object();

    private volatile AgentRealtimeSnapshot latestSnapshot = AgentRealtimeSnapshot.INITIAL;
    @Nullable
    private volatile AgentEndpointPort activeAmbientEndpoint;
    @Nullable
    private volatile AgentEndpointPort activePrivateStreamEndpoint;
    @Nullable
    private volatile com.ggec.iot.domain.device.port.Subscription standbyVadAudioSub;
    @Nullable
    private volatile String trackedSessionId;
    @Nullable
    private volatile String lastExplicitStartEndpointId;
    @Nullable
    private volatile String lastDispatchedVoiceModelKey;
    private volatile boolean switchingVoiceModelInProgress;
    private volatile SessionOwnership ownership = SessionOwnership.NONE;
    private volatile boolean sessionObservedActive;
    private volatile boolean fullScreenCallAttached;
    private volatile AiAudioInputSource selectedInputSource = AiAudioInputSource.BLUETOOTH_DEVICE;

    public AgentSessionOrchestrator(
            @NonNull DeviceNodeFederation federation,
            @NonNull SessionGateway gateway,
            @NonNull Supplier<AiSettings> settingsSupplier,
            @NonNull HostCallbacks callbacks) {
        this.federation = Objects.requireNonNull(federation, "federation");
        this.gateway = Objects.requireNonNull(gateway, "gateway");
        this.settingsSupplier = Objects.requireNonNull(settingsSupplier, "settingsSupplier");
        this.callbacks = Objects.requireNonNull(callbacks, "callbacks");
    }

    @NonNull
    public DeviceNodeFederation federation() {
        return federation;
    }

    @NonNull
    public SessionOwnership ownership() {
        return ownership;
    }

    @NonNull
    public AiAudioInputSource selectedInputSource() {
        return selectedInputSource;
    }

    /** 接收平台侧映射后的实时运行快照，维护所有权状态机并向外广播。 */
    public void onRuntimeSnapshot(@NonNull AgentRealtimeSnapshot snapshot) {
        Objects.requireNonNull(snapshot, "snapshot");
        latestSnapshot = snapshot;

        AgentEndpointPort streamToStop = null;
        synchronized (stateLock) {
            AgentRealtimeView active = snapshot.activeRealtime();
            boolean currentlyActive = active != null && active.running();
            boolean failed = active != null && !active.running() && active.errorKind() != null;

            if (currentlyActive) {
                if (trackedSessionId == null || trackedSessionId.equals(active.sessionId())) {
                    trackedSessionId = active.sessionId();
                    sessionObservedActive = true;
                }
            } else if (failed && (trackedSessionId == null || trackedSessionId.equals(active.sessionId()))) {
                // 失败时无论此前所有权为何（含 DEVICE_AMBIENT），统一重置为 NONE 并停止外设媒体流。
                sessionObservedActive = false;
                trackedSessionId = null;
                activeAmbientEndpoint = null;
                lastExplicitStartEndpointId = null;
                lastDispatchedVoiceModelKey = null;
                setOwnershipLocked(SessionOwnership.NONE, "runtime_failed");
                streamToStop = detachPrivateStreamLocked();
            } else if (active == null && sessionObservedActive) {
                // 底层会话已完全关闭：无论此前是否为 DEVICE_AMBIENT，必须重置所有权避免僵死状态。
                sessionObservedActive = false;
                trackedSessionId = null;
                activeAmbientEndpoint = null;
                lastExplicitStartEndpointId = null;
                lastDispatchedVoiceModelKey = null;
                setOwnershipLocked(SessionOwnership.NONE, "runtime_closed");
                streamToStop = detachPrivateStreamLocked();
            }
        }

        if (streamToStop != null) {
            streamToStop.stopMediaStream();
        }
        for (Consumer<AgentRealtimeSnapshot> obs : observers) {
            obs.accept(snapshot);
        }
    }

    public void clear() {
        stopStandbyVadFeed();
        observers.clear();
        AgentEndpointPort streamToStop;
        synchronized (stateLock) {
            trackedSessionId = null;
            activeAmbientEndpoint = null;
            lastExplicitStartEndpointId = null;
            lastDispatchedVoiceModelKey = null;
            setOwnershipLocked(SessionOwnership.NONE, "orchestrator_cleared");
            sessionObservedActive = false;
            fullScreenCallAttached = false;
            streamToStop = detachPrivateStreamLocked();
        }
        if (streamToStop != null) {
            streamToStop.stopMediaStream();
        }
    }

    // ---- AgentRealtimePort ----

    @Override
    public void openOrAttachVoiceCall(@NonNull VoiceDuplex duplex) {
        Objects.requireNonNull(duplex, "duplex");
        String switchExistingSid = null;
        AgentRealtimeMode switchMode = null;
        AgentEndpointPort endpointToStartStream = null;
        OpenCommand openCommand = null;

        synchronized (stateLock) {
            fullScreenCallAttached = true;
            AgentEndpointPort primary = resolvePrimaryNodeLocked();
            AgentEndpointPort.DispatchProfile profile = primary != null
                    ? primary.dispatchProfile()
                    : AgentEndpointPort.DispatchProfile.DIRECT_CALL;
            boolean wearableProfile = profile.retainAmbientOnUiRelease();
            AgentRealtimeMode configuredMode = configuredSessionMode(wearableProfile);

            String existingSid = resolveRunningSessionIdLocked();
            if (existingSid != null) {
                if (wearableProfile && primary != null) {
                    activeAmbientEndpoint = primary;
                }
                if (ownership == SessionOwnership.DEVICE_SINGLE_TURN) {
                    setOwnershipLocked(
                            wearableProfile ? SessionOwnership.DEVICE_AMBIENT : SessionOwnership.HOST_CALL,
                            "voice_call_attached");
                }
                switchExistingSid = existingSid;
                switchMode = configuredMode;
            } else {
                AgentEndpointPort privateEndpoint = federation.findConnectedPrivateStreamNode();
                boolean usePrivateStream = privateEndpoint != null
                        && selectedInputSource == AiAudioInputSource.BLUETOOTH_DEVICE;
                boolean attachVisual = privateEndpoint != null && privateEndpoint.isVisualStreamActive();

                if (wearableProfile && primary != null) {
                    activeAmbientEndpoint = primary;
                    setOwnershipLocked(SessionOwnership.DEVICE_AMBIENT, "open_voice_call_wearable");
                } else {
                    activeAmbientEndpoint = null;
                    setOwnershipLocked(SessionOwnership.HOST_CALL, "open_voice_call_host");
                }
                sessionObservedActive = false;
                if (usePrivateStream && privateEndpoint != null) {
                    activePrivateStreamEndpoint = privateEndpoint;
                    if (!privateEndpoint.isAmbientStreamActive()) {
                        endpointToStartStream = privateEndpoint;
                    }
                }
                openCommand = new OpenCommand(
                        usePrivateStream ? privateEndpoint : null,
                        usePrivateStream,
                        attachVisual,
                        duplex,
                        configuredMode,
                        null,
                        16_000);
            }
        }
        if (switchExistingSid != null && switchMode != null) {
            gateway.sendSwitchMode(switchExistingSid, switchMode, duplex);
            gateway.dispatchSessionStartTrigger(LOCAL_UI_ENDPOINT_ID, false, true);
            return;
        }
        if (endpointToStartStream != null) {
            endpointToStartStream.startMediaStream();
        }
        if (openCommand != null) {
            String openedSid = gateway.openSession(openCommand);
            synchronized (stateLock) {
                if (trackedSessionId == null) {
                    trackedSessionId = openedSid;
                }
            }
        }
        gateway.dispatchSessionStartTrigger(LOCAL_UI_ENDPOINT_ID, false, true);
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
            AgentEndpointPort ambientEp = activeAmbientEndpoint != null && activeAmbientEndpoint.isConnected()
                    ? activeAmbientEndpoint
                    : federation.primaryAmbientCapableNode();
            retainAmbient = ambientEp != null
                    && ambientEp.isConnected()
                    && ambientEp.dispatchProfile().retainAmbientOnUiRelease();
            if (retainAmbient) {
                activeAmbientEndpoint = ambientEp;
                setOwnershipLocked(SessionOwnership.DEVICE_AMBIENT, "ui_released_retain_ambient");
            }
        }
        if (retainAmbient) {
            AgentRealtimeMode backgroundMode = configuredSessionMode(true);
            if (backgroundMode == AgentRealtimeMode.INTERACTIVE_CALL) {
                backgroundMode = AgentRealtimeMode.TOUCH_TO_TALK;
            }
            gateway.sendSwitchMode(activeSid, backgroundMode, null);
        } else {
            hangUpVoiceCall();
        }
    }

    @Override
    public void hangUpVoiceCall() {
        String closingSid;
        AgentEndpointPort streamToStop;
        synchronized (stateLock) {
            fullScreenCallAttached = false;
            sessionObservedActive = false;
            activeAmbientEndpoint = null;
            lastExplicitStartEndpointId = null;
            lastDispatchedVoiceModelKey = null;
            setOwnershipLocked(SessionOwnership.NONE, "hang_up_voice_call");
            closingSid = resolveActiveOrTrackedSessionIdLocked();
            trackedSessionId = null;
            streamToStop = detachPrivateStreamLocked();
        }
        gateway.dispatchSessionStopTrigger(LOCAL_UI_ENDPOINT_ID, StopReason.USER_REQUESTED);
        if (closingSid != null) {
            gateway.closeSession(closingSid);
        }
        if (streamToStop != null) {
            streamToStop.stopMediaStream();
        } else {
            AgentEndpointPort fallbackPrivate = federation.findConnectedPrivateStreamNode();
            if (fallbackPrivate != null) {
                fallbackPrivate.stopMediaStream();
            }
        }
    }

    @Override
    public void setVoiceMuted(boolean muted) {
        String sid = activeOrTrackedSessionId();
        if (sid != null) {
            gateway.sendSetMuted(sid, muted);
        }
    }

    @Override
    public void setVoicePaused(boolean paused) {
        String sid = activeOrTrackedSessionId();
        if (sid != null) {
            gateway.sendSetPaused(sid, paused);
        }
    }

    @Override
    public void setVoiceDuplex(@NonNull VoiceDuplex duplex) {
        Objects.requireNonNull(duplex, "duplex");
        callbacks.onPersistDefaultDuplex(duplex);
        String sid = activeOrTrackedSessionId();
        if (sid != null) {
            gateway.sendSetDuplex(sid, duplex);
        }
    }

    @Override
    public void setMessageTiming(@NonNull AiMessageTiming timing) {
        Objects.requireNonNull(timing, "timing");
        String sid = activeOrTrackedSessionId();
        if (sid != null) {
            gateway.sendSwitchMode(sid, timing.toRealtimeMode(), null);
        }
    }

    @Override
    public void interruptVoice() {
        String sid = activeOrTrackedSessionId();
        if (sid != null) {
            gateway.sendInterrupt(sid);
        }
    }

    @Override
    public void commitVoiceTurn() {
        String sid;
        String origin;
        synchronized (stateLock) {
            sid = resolveActiveOrTrackedSessionIdLocked();
            origin = lastExplicitStartEndpointId != null ? lastExplicitStartEndpointId : LOCAL_UI_ENDPOINT_ID;
        }
        if (sid != null) {
            gateway.sendActivityEnd(sid, origin, null, false);
        }
    }

    @Override
    public void beginInstantMessage() {
        String sid;
        synchronized (stateLock) {
            lastExplicitStartEndpointId = LOCAL_UI_ENDPOINT_ID;
            sid = resolveActiveOrTrackedSessionIdLocked();
        }
        if (sid != null) {
            gateway.sendActivityStart(sid, LOCAL_UI_ENDPOINT_ID, null, true);
        }
    }

    @Override
    public void commitInstantMessage() {
        String sid;
        String origin;
        synchronized (stateLock) {
            sid = resolveActiveOrTrackedSessionIdLocked();
            origin = lastExplicitStartEndpointId != null ? lastExplicitStartEndpointId : LOCAL_UI_ENDPOINT_ID;
        }
        if (sid != null) {
            gateway.sendActivityEnd(sid, origin, null, false);
        }
    }

    @Override
    public void cancelInstantMessage() {
        String sid;
        String origin;
        synchronized (stateLock) {
            sid = resolveActiveOrTrackedSessionIdLocked();
            origin = lastExplicitStartEndpointId != null ? lastExplicitStartEndpointId : LOCAL_UI_ENDPOINT_ID;
        }
        if (sid != null) {
            gateway.sendActivityCancel(sid, origin, null);
        }
    }

    @Override
    public void sendVoiceText(@NonNull String text) {
        Objects.requireNonNull(text, "text");
        String sid = activeOrTrackedSessionId();
        if (sid != null) {
            gateway.sendTextContent(sid, LOCAL_UI_ENDPOINT_ID, text);
        }
    }

    @Override
    public void setAudioInputSource(@NonNull AiAudioInputSource source) {
        Objects.requireNonNull(source, "source");
        selectedInputSource = source;
        if (source == AiAudioInputSource.MUTED) {
            setVoiceMuted(true);
            return;
        }
        setVoiceMuted(false);
        AgentEndpointPort privateEndpoint = federation.findConnectedPrivateStreamNode();
        boolean usePrivateStream = source == AiAudioInputSource.BLUETOOTH_DEVICE && privateEndpoint != null;

        AgentEndpointPort streamToStop = null;
        String sid;
        synchronized (stateLock) {
            if (usePrivateStream && privateEndpoint != null) {
                federation.selectUserNode(privateEndpoint.endpointId());
                if (activePrivateStreamEndpoint != null && activePrivateStreamEndpoint != privateEndpoint) {
                    streamToStop = activePrivateStreamEndpoint;
                }
                activePrivateStreamEndpoint = privateEndpoint;
            } else {
                // 切回 PHONE_MIC 时必须主动停止此前开启的外设私有媒体流，消除 BLE 流泄漏。
                federation.selectUserNode(LOCAL_UI_ENDPOINT_ID);
                streamToStop = detachPrivateStreamLocked();
            }
            sid = resolveActiveOrTrackedSessionIdLocked();
        }

        if (streamToStop != null) {
            streamToStop.stopMediaStream();
        }
        if (usePrivateStream && privateEndpoint != null && !privateEndpoint.isAmbientStreamActive()) {
            privateEndpoint.startMediaStream();
        }
        if (sid != null) {
            gateway.sendSwitchAudioRoute(sid, usePrivateStream ? privateEndpoint : null, usePrivateStream);
        }
    }

    @Override
    public void switchVoiceModel(@NonNull AiVoiceModel model) {
        Objects.requireNonNull(model, "model");
        String resolvedModelId;
        switchingVoiceModelInProgress = true;
        try {
            resolvedModelId = callbacks.onPersistVoiceModel(model);
        } finally {
            switchingVoiceModelInProgress = false;
        }
        String key = model.id() + ":" + resolvedModelId;
        String sid;
        synchronized (stateLock) {
            lastDispatchedVoiceModelKey = key;
            sid = resolveActiveOrTrackedSessionIdLocked();
        }
        if (sid != null) {
            gateway.sendSwitchModel(sid, model, resolvedModelId);
        }
    }

    /**
     * 响应单一设置数据源（{@code AiSettingsRepository}）的语音服务商或实时子模型变更，
     * 确保从「AI 模型配置」或「AI 对话」等任意入口修改模型后，当前在途/后台光球实时会话立即热切生效。
     */
    public void onVoiceSettingsChanged(@NonNull AiSettings previous, @NonNull AiSettings next) {
        Objects.requireNonNull(previous, "previous");
        Objects.requireNonNull(next, "next");
        if (switchingVoiceModelInProgress) {
            return;
        }
        AiVoiceModel prevModel = previous.voice().model();
        String prevResolved = previous.voice().resolvedRealtimeModel();
        AiVoiceModel nextModel = next.voice().model();
        String nextResolved = next.voice().resolvedRealtimeModel();
        if (prevModel == nextModel && Objects.equals(prevResolved, nextResolved)) {
            return;
        }
        String key = nextModel.id() + ":" + nextResolved;
        String sid;
        synchronized (stateLock) {
            if (key.equals(lastDispatchedVoiceModelKey)) {
                return;
            }
            sid = resolveRunningSessionIdLocked();
            if (sid == null) {
                return;
            }
            lastDispatchedVoiceModelKey = key;
        }
        AppLog.i("AgentSessionOrchestrator",
                "Voice model setting changed while session active -> hot-switching sid=" + sid
                        + " model=" + nextModel.id() + ":" + nextResolved);
        gateway.sendSwitchModel(sid, nextModel, nextResolved);
    }

    @Override
    public boolean canUseExternalDeviceAudio() {
        return federation.findConnectedPrivateStreamNode() != null;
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

    // ---- DeviceSignalBridgePort ----

    @Override
    public void onEndpointEvent(
            @NonNull AgentEndpointPort endpoint,
            @NonNull AgentEndpointPort.EndpointEvent event) {
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(event, "event");

        if (event instanceof AgentEndpointPort.EndpointEvent.Connected) {
            federation.onNodeConnected(endpoint);
        }
        callbacks.onDeviceAvailabilityChanged();

        if (event instanceof AgentEndpointPort.EndpointEvent.AmbientStreamChanged av) {
            gateway.dispatchAmbientStreamTrigger(endpoint.endpointId(), av.audioActive(), av.visualActive());
            handleAmbientStream(endpoint, av.audioActive(), av.visualActive());
        } else if (event instanceof AgentEndpointPort.EndpointEvent.SessionStartRequested start) {
            federation.markActiveTrigger(endpoint.endpointId());
            gateway.dispatchSessionStartTrigger(endpoint.endpointId(), start.singleTurn(), false);
            handleExplicitSessionStart(endpoint, start.singleTurn());
        } else if (event instanceof AgentEndpointPort.EndpointEvent.SessionStopRequested) {
            gateway.dispatchSessionStopTrigger(endpoint.endpointId(), StopReason.ENDPOINT_RELEASED);
            handleExplicitSessionStop(endpoint.endpointId());
        } else if (event instanceof AgentEndpointPort.EndpointEvent.PhysicalVadChanged vad) {
            if (vad.speaking()) {
                federation.markActiveTrigger(endpoint.endpointId());
            }
            gateway.dispatchPhysicalVadTrigger(
                    endpoint.endpointId(), vad.speaking(), vad.confidence(), vad.standaloneAudio(), vad.turnToken());
            if (gateway.usesHybridCascadeWakeup(endpoint.endpointId())) {
                if (vad.speaking()) {
                    startStandbyVadFeed(endpoint);
                } else {
                    stopStandbyVadFeed();
                }
            }
        } else if (event instanceof AgentEndpointPort.EndpointEvent.GlobalAiEnableSynced enable) {
            callbacks.onGlobalEnabledSyncedFromEndpoint(enable.enabled());
        } else if (event instanceof AgentEndpointPort.EndpointEvent.Disconnected) {
            DeviceNodeFederation.NodeHandoff handoff = federation.onNodeDisconnected(endpoint.endpointId());
            gateway.dispatchEndpointDisconnectedTrigger(endpoint.endpointId());
            handleEndpointDisconnected(endpoint, handoff);
        }
    }

    // ---- Wakeup Callback Handlers (called by thin RealtimeChannelAdapter) ----

    public void onPhysicalActivityStart(
            @NonNull String endpointId,
            boolean standaloneAudio,
            boolean allowEphemeral,
            @Nullable String turnToken) {
        if (!gateway.isGlobalEnabled()) {
            return;
        }
        AgentEndpointPort endpoint = federation.findById(endpointId);
        synchronized (stateLock) {
            lastExplicitStartEndpointId = endpointId;
            String existingSid = resolveRunningSessionIdLocked();
            if (existingSid != null) {
                gateway.sendActivityStart(existingSid, endpointId, turnToken, true);
                return;
            }
            if (!allowEphemeral || endpoint == null) {
                return;
            }
            boolean usePrivate = endpoint.audioTransportMode() == AiAudioTransportMode.DEVICE_PRIVATE_STREAM;
            setOwnershipLocked(SessionOwnership.DEVICE_SINGLE_TURN, "physical_activity_start");
            sessionObservedActive = false;
            if (usePrivate) {
                activePrivateStreamEndpoint = endpoint;
            }
            String newSid = gateway.openSession(new OpenCommand(
                    usePrivate ? endpoint : null,
                    usePrivate,
                    false,
                    VoiceDuplex.HALF_DUPLEX,
                    AgentRealtimeMode.SINGLE_TURN_QA,
                    null,
                    16_000));
            trackedSessionId = newSid;
            gateway.sendActivityStart(newSid, endpointId, turnToken, true);
        }
    }

    public void onPhysicalActivityEnd(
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
            gateway.sendActivityEnd(sid, endpointId, turnToken, shouldAutoClose);
        }
    }

    public void onHybridWakeupAccepted(
            @NonNull String endpointId,
            @NonNull byte[] preRollPcm16,
            int sampleRateHz) {
        stopStandbyVadFeed();
        if (!gateway.isGlobalEnabled()) {
            return;
        }
        AgentEndpointPort endpoint = federation.findById(endpointId);
        synchronized (stateLock) {
            lastExplicitStartEndpointId = endpointId;
            String existingSid = resolveRunningSessionIdLocked();
            if (existingSid != null) {
                gateway.sendActivityStart(existingSid, endpointId, null, true);
                return;
            }
            boolean usePrivate = endpoint != null
                    && endpoint.audioTransportMode() == AiAudioTransportMode.DEVICE_PRIVATE_STREAM;
            boolean attachVisual = endpoint != null && endpoint.isVisualStreamActive();
            setOwnershipLocked(SessionOwnership.HOST_CALL, "hybrid_wakeup_accepted");
            sessionObservedActive = false;
            if (usePrivate && endpoint != null) {
                activePrivateStreamEndpoint = endpoint;
            }
            trackedSessionId = gateway.openSession(new OpenCommand(
                    usePrivate ? endpoint : null,
                    usePrivate,
                    attachVisual,
                    configuredInteractiveDuplex(),
                    AgentRealtimeMode.INTERACTIVE_CALL,
                    preRollPcm16,
                    sampleRateHz));
        }
    }

    // ---- Internal Orchestration ----

    private void handleAmbientStream(
            @NonNull AgentEndpointPort endpoint,
            boolean active,
            boolean hasVideo) {
        if (!endpoint.dispatchProfile().proactiveAmbientWakeup()) {
            return;
        }
        if (active && !gateway.supportsProactiveAmbientWakeup(endpoint.endpointId())) {
            return;
        }
        synchronized (stateLock) {
            if (active) {
                federation.markActiveTrigger(endpoint.endpointId());
                String existingSid = resolveRunningSessionIdLocked();
                if (existingSid != null) {
                    activeAmbientEndpoint = endpoint;
                    activePrivateStreamEndpoint = endpoint;
                    if (ownership == SessionOwnership.NONE || ownership == SessionOwnership.DEVICE_SINGLE_TURN) {
                        setOwnershipLocked(SessionOwnership.DEVICE_AMBIENT, "ambient_stream_active");
                        gateway.sendSwitchMode(existingSid, configuredSessionMode(true), null);
                    }
                    if (selectedInputSource == AiAudioInputSource.BLUETOOTH_DEVICE) {
                        gateway.sendSwitchAudioRoute(existingSid, endpoint, true);
                    }
                    if (hasVideo) {
                        gateway.sendAttachVisual(existingSid, endpoint);
                    } else {
                        gateway.sendDetachVisual(existingSid, endpoint);
                    }
                    return;
                }
                if (!gateway.isGlobalEnabled()) {
                    return;
                }
                activeAmbientEndpoint = endpoint;
                activePrivateStreamEndpoint = endpoint;
                setOwnershipLocked(SessionOwnership.DEVICE_AMBIENT, "ambient_stream_open");
                sessionObservedActive = false;
                trackedSessionId = gateway.openSession(new OpenCommand(
                        endpoint,
                        true,
                        hasVideo,
                        configuredInteractiveDuplex(),
                        configuredSessionMode(true),
                        null,
                        16_000));
            } else {
                if (activeAmbientEndpoint == endpoint) {
                    activeAmbientEndpoint = null;
                }
                if (!fullScreenCallAttached && ownership != SessionOwnership.DEVICE_SINGLE_TURN) {
                    setOwnershipLocked(SessionOwnership.NONE, "ambient_stream_stopped");
                    sessionObservedActive = false;
                    activePrivateStreamEndpoint = null;
                    String closingSid = resolveActiveOrTrackedSessionIdLocked();
                    trackedSessionId = null;
                    if (closingSid != null) {
                        gateway.closeSession(closingSid);
                    }
                } else {
                    String sid = resolveRunningSessionIdLocked();
                    if (sid != null) {
                        gateway.sendDetachVisual(sid, endpoint);
                    }
                }
            }
        }
    }

    private void handleExplicitSessionStart(@NonNull AgentEndpointPort endpoint, boolean singleTurn) {
        if (!gateway.isGlobalEnabled()) {
            return;
        }
        synchronized (stateLock) {
            lastExplicitStartEndpointId = endpoint.endpointId();
            String existingSid = resolveRunningSessionIdLocked();
            if (existingSid != null) {
                gateway.sendActivityStart(existingSid, endpoint.endpointId(), null, true);
                return;
            }
            boolean usePrivate = endpoint.audioTransportMode() == AiAudioTransportMode.DEVICE_PRIVATE_STREAM;
            AgentRealtimeMode mode = singleTurn
                    ? AgentRealtimeMode.SINGLE_TURN_QA
                    : AgentRealtimeMode.INTERACTIVE_CALL;
            setOwnershipLocked(
                    singleTurn ? SessionOwnership.DEVICE_SINGLE_TURN : SessionOwnership.HOST_CALL,
                    singleTurn ? "explicit_single_turn_start" : "explicit_session_start");
            sessionObservedActive = false;
            if (usePrivate) {
                activePrivateStreamEndpoint = endpoint;
            }
            trackedSessionId = gateway.openSession(new OpenCommand(
                    usePrivate ? endpoint : null,
                    usePrivate,
                    false,
                    singleTurn ? VoiceDuplex.HALF_DUPLEX : configuredInteractiveDuplex(),
                    mode,
                    null,
                    16_000));
        }
    }

    private void handleExplicitSessionStop(@NonNull String endpointId) {
        boolean shouldAutoClose;
        String sid;
        synchronized (stateLock) {
            shouldAutoClose = ownership == SessionOwnership.DEVICE_SINGLE_TURN && !fullScreenCallAttached;
            sid = resolveRunningSessionIdLocked();
        }
        if (sid != null) {
            gateway.sendActivityEnd(sid, endpointId, null, shouldAutoClose);
        }
    }

    private void handleEndpointDisconnected(
            @NonNull AgentEndpointPort endpoint,
            @NonNull DeviceNodeFederation.NodeHandoff handoff) {
        String closingSid = null;
        String handoffSid = null;
        AgentEndpointPort handoffAudio = null;
        boolean handoffUsePrivate = false;

        synchronized (stateLock) {
            if (activeAmbientEndpoint == endpoint) {
                activeAmbientEndpoint = null;
            }
            if (activePrivateStreamEndpoint == endpoint) {
                activePrivateStreamEndpoint = null;
            }
            if (endpoint.endpointId().equals(lastExplicitStartEndpointId)) {
                lastExplicitStartEndpointId = null;
            }
            AgentEndpointPort remainingAudio = handoff.nextPrimaryAudio();
            if (fullScreenCallAttached && handoff.audioPrimaryChanged()) {
                // 全屏通话中某个节点断开时平滑交接给下一个主音频节点或本地手机麦克风。
                handoffSid = resolveRunningSessionIdLocked();
                if (remainingAudio != null
                        && remainingAudio.audioTransportMode() == AiAudioTransportMode.DEVICE_PRIVATE_STREAM
                        && selectedInputSource == AiAudioInputSource.BLUETOOTH_DEVICE) {
                    handoffAudio = remainingAudio;
                    handoffUsePrivate = true;
                    activePrivateStreamEndpoint = remainingAudio;
                }
            } else if (!fullScreenCallAttached) {
                if (ownership != SessionOwnership.HOST_CALL) {
                    setOwnershipLocked(SessionOwnership.NONE, "endpoint_disconnected");
                }
                if (remainingAudio == null || ownership == SessionOwnership.NONE) {
                    sessionObservedActive = false;
                    closingSid = resolveActiveOrTrackedSessionIdLocked();
                    trackedSessionId = null;
                }
            }
        }
        if (handoffSid != null) {
            gateway.sendDetachVisual(handoffSid, endpoint);
            gateway.sendSwitchAudioRoute(handoffSid, handoffAudio, handoffUsePrivate);
        }
        if (closingSid != null) {
            gateway.closeSession(closingSid);
        }
    }

    private void setOwnershipLocked(@NonNull SessionOwnership next, @NonNull String reason) {
        SessionOwnership prev = ownership;
        if (prev == next) {
            return;
        }
        ownership = next;
        AppLog.stateTransition("AgentSessionOrchestrator", "SessionOwnership",
                prev.name(), next.name(), reason);
    }

    @Nullable
    private AgentEndpointPort detachPrivateStreamLocked() {
        AgentEndpointPort prev = activePrivateStreamEndpoint;
        activePrivateStreamEndpoint = null;
        return prev;
    }

    @Nullable
    private AgentEndpointPort resolvePrimaryNodeLocked() {
        AgentEndpointPort ambient = federation.primaryAmbientCapableNode();
        if (ambient != null) {
            return ambient;
        }
        return federation.primaryAudioNode();
    }

    @Nullable
    private String activeOrTrackedSessionId() {
        synchronized (stateLock) {
            return resolveActiveOrTrackedSessionIdLocked();
        }
    }

    @Nullable
    private String resolveRunningSessionIdLocked() {
        if (trackedSessionId != null) {
            return trackedSessionId;
        }
        String live = gateway.activeRunningSessionId();
        if (live != null) {
            trackedSessionId = live;
            return live;
        }
        return null;
    }

    @Nullable
    private String resolveActiveOrTrackedSessionIdLocked() {
        if (trackedSessionId != null) {
            return trackedSessionId;
        }
        return gateway.activeOrLastSessionId();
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
                    gateway.feedStandbyAudio(endpoint.endpointId(), pcm, rate));
        }
    }

    private void stopStandbyVadFeed() {
        com.ggec.iot.domain.device.port.Subscription sub = standbyVadAudioSub;
        standbyVadAudioSub = null;
        if (sub != null) {
            sub.unsubscribe();
        }
    }

    @NonNull
    private VoiceDuplex configuredInteractiveDuplex() {
        AiSettings loaded = safeSettings();
        return loaded.voice().defaultDuplex();
    }

    @NonNull
    private AgentRealtimeMode configuredSessionMode(boolean wearableProfile) {
        AiSettings loaded = safeSettings();
        return loaded.voice().messageTimingForWearable(wearableProfile).toRealtimeMode();
    }

    @NonNull
    private AiSettings safeSettings() {
        try {
            AiSettings loaded = settingsSupplier.get();
            return loaded != null ? loaded : AiSettings.EMPTY;
        } catch (RuntimeException ignored) {
            return AiSettings.EMPTY;
        }
    }
}
