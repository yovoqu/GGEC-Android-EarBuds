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
import com.ggec.iot.domain.ai.voice.VoiceTurnPolicy;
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
 *   <li>持久化副作用（默认交流模式 / 语音模型选择）经由回调向外发出，Provider 层保持零写盘纯翻译。</li>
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
            @NonNull VoiceTurnPolicy turnPolicy,
            @NonNull AgentRealtimeMode mode,
            @Nullable byte[] preRollPcm16,
            int sampleRateHz) {

        public OpenCommand {
            Objects.requireNonNull(turnPolicy, "turnPolicy");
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
                @Nullable VoiceTurnPolicy turnPolicy);

        void sendSetMuted(@NonNull String sessionId, boolean muted);

        void sendSetPaused(@NonNull String sessionId, boolean paused);

        void sendSetTurnPolicy(@NonNull String sessionId, @NonNull VoiceTurnPolicy turnPolicy);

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

        @NonNull
        default com.ggec.iot.domain.device.port.Subscription subscribeStandbyAudio(
                @NonNull AgentEndpointPort endpoint,
                @NonNull AgentEndpointPort.PcmConsumer consumer) {
            return endpoint.subscribeAudioStream(consumer);
        }
    }

    /** 宿主策略与持久化副作用回调（由 wiring 注入至 Domain UseCase / Repository）。 */
    public interface HostCallbacks {
        void onPersistTurnPolicy(@NonNull VoiceTurnPolicy turnPolicy);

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
    @Nullable
    private volatile VoiceTurnPolicy lastDispatchedTurnPolicy;
    @Nullable
    private volatile AgentRealtimeMode lastDispatchedMode;
    private volatile boolean switchingVoiceModelInProgress;
    private volatile boolean switchingTurnPolicyInProgress;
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
                    if (lastDispatchedMode == null) {
                        lastDispatchedMode = active.mode();
                    }
                    if (lastDispatchedTurnPolicy == null) {
                        lastDispatchedTurnPolicy = active.turnPolicy();
                    }
                }
            } else if (failed && (trackedSessionId == null || trackedSessionId.equals(active.sessionId()))) {
                // 失败时无论此前所有权为何（含 DEVICE_AMBIENT），统一重置为 NONE 并停止外设媒体流。
                sessionObservedActive = false;
                trackedSessionId = null;
                activeAmbientEndpoint = null;
                lastExplicitStartEndpointId = null;
                lastDispatchedVoiceModelKey = null;
                lastDispatchedTurnPolicy = null;
                lastDispatchedMode = null;
                setOwnershipLocked(SessionOwnership.NONE, "runtime_failed");
                streamToStop = detachPrivateStreamLocked();
            } else if (active == null && sessionObservedActive) {
                // 底层会话已完全关闭：无论此前是否为 DEVICE_AMBIENT，必须重置所有权避免僵死状态。
                sessionObservedActive = false;
                trackedSessionId = null;
                activeAmbientEndpoint = null;
                lastExplicitStartEndpointId = null;
                lastDispatchedVoiceModelKey = null;
                lastDispatchedTurnPolicy = null;
                lastDispatchedMode = null;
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
            lastDispatchedTurnPolicy = null;
            lastDispatchedMode = null;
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
    public void openOrAttachVoiceCall(@NonNull VoiceTurnPolicy turnPolicy) {
        Objects.requireNonNull(turnPolicy, "turnPolicy");
        String switchExistingSid = null;
        AgentRealtimeMode switchMode = null;
        AgentEndpointPort endpointToStartStream = null;
        OpenCommand openCommand = null;
        String gatewayRunningSid = gateway.activeRunningSessionId();

        synchronized (stateLock) {
            fullScreenCallAttached = true;
            AgentEndpointPort primary = resolvePrimaryNodeLocked();
            AgentEndpointPort.DispatchProfile profile = primary != null
                    ? primary.dispatchProfile()
                    : AgentEndpointPort.DispatchProfile.DIRECT_CALL;
            boolean wearableProfile = profile.retainAmbientOnUiRelease();
            AgentRealtimeMode configuredMode = configuredSessionMode(wearableProfile);

            String existingSid = resolveRunningSessionIdLocked(gatewayRunningSid);
            if (existingSid != null) {
                if (wearableProfile && primary != null) {
                    activeAmbientEndpoint = primary;
                }
                boolean wasSingleTurn = ownership == SessionOwnership.DEVICE_SINGLE_TURN;
                if (wasSingleTurn) {
                    setOwnershipLocked(
                            wearableProfile ? SessionOwnership.DEVICE_AMBIENT : SessionOwnership.HOST_CALL,
                            "voice_call_attached");
                }
                boolean needsSwitch = wasSingleTurn
                        || lastDispatchedMode != configuredMode
                        || lastDispatchedTurnPolicy != turnPolicy;
                if (needsSwitch) {
                    lastDispatchedMode = configuredMode;
                    lastDispatchedTurnPolicy = turnPolicy;
                    switchExistingSid = existingSid;
                    switchMode = configuredMode;
                }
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
                lastDispatchedMode = configuredMode;
                lastDispatchedTurnPolicy = turnPolicy;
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
                        turnPolicy,
                        configuredMode,
                        null,
                        16_000);
            }
        }
        if (switchExistingSid != null && switchMode != null) {
            gateway.sendSwitchMode(switchExistingSid, switchMode, turnPolicy);
            gateway.dispatchSessionStartTrigger(LOCAL_UI_ENDPOINT_ID, false, true);
            return;
        }
        if (openCommand == null) {
            // 复连已处于目标模式与轮次策略的会话：零 SwitchMode 抖动，直接接管全屏 UI
            gateway.dispatchSessionStartTrigger(LOCAL_UI_ENDPOINT_ID, false, true);
            return;
        }
        if (endpointToStartStream != null) {
            endpointToStartStream.startMediaStream();
        }
        String openedSid = gateway.openSession(openCommand);
        synchronized (stateLock) {
            if (trackedSessionId == null) {
                trackedSessionId = openedSid;
            }
        }
        gateway.dispatchSessionStartTrigger(LOCAL_UI_ENDPOINT_ID, false, true);
    }

    @Override
    public void releaseVoiceCallUi() {
        String activeSid;
        boolean retainOnOrb;
        AgentRealtimeMode syncModeIfNeeded = null;
        String gatewayRunningSid = gateway.activeRunningSessionId();
        synchronized (stateLock) {
            fullScreenCallAttached = false;
            activeSid = resolveRunningSessionIdLocked(gatewayRunningSid);
            if (activeSid == null) {
                return;
            }
            AgentEndpointPort ambientEp = activeAmbientEndpoint != null && activeAmbientEndpoint.isConnected()
                    ? activeAmbientEndpoint
                    : federation.primaryAmbientCapableNode();
            boolean retainAmbient = ambientEp != null
                    && ambientEp.isConnected()
                    && ambientEp.dispatchProfile().retainAmbientOnUiRelease();
            if (retainAmbient) {
                activeAmbientEndpoint = ambientEp;
                setOwnershipLocked(SessionOwnership.DEVICE_AMBIENT, "ui_released_retain_ambient");
                // 三模式与展示容器（全屏页 vs 悬浮球）严格正交：
                // 退出全屏页仅切换呈现载体，绝不篡改用户已配置的模式（例如实时对话必须保持 INTERACTIVE_CALL）。
                AgentRealtimeMode desiredMode = configuredSessionMode(true);
                if (lastDispatchedMode != desiredMode) {
                    lastDispatchedMode = desiredMode;
                    syncModeIfNeeded = desiredMode;
                }
                retainOnOrb = true;
            } else if (ownership == SessionOwnership.HOST_CALL
                    || ownership == SessionOwnership.DEVICE_SINGLE_TURN) {
                // 手机/蓝牙耳机主动发起的实时会话返回上一级页面时同样平滑交由悬浮球承接，
                // 仅在用户显式点击挂断/结束时才终止底层会话。
                retainOnOrb = true;
            } else {
                retainOnOrb = false;
            }
        }
        if (retainOnOrb) {
            if (syncModeIfNeeded != null) {
                gateway.sendSwitchMode(activeSid, syncModeIfNeeded, null);
            }
        } else {
            hangUpVoiceCall();
        }
    }

    @Override
    public void hangUpVoiceCall() {
        String closingSid;
        AgentEndpointPort streamToStop;
        String gatewayLastSid = gateway.activeOrLastSessionId();
        synchronized (stateLock) {
            fullScreenCallAttached = false;
            sessionObservedActive = false;
            activeAmbientEndpoint = null;
            lastExplicitStartEndpointId = null;
            lastDispatchedVoiceModelKey = null;
            lastDispatchedTurnPolicy = null;
            lastDispatchedMode = null;
            setOwnershipLocked(SessionOwnership.NONE, "hang_up_voice_call");
            closingSid = resolveActiveOrTrackedSessionIdLocked(gatewayLastSid);
            trackedSessionId = null;
            streamToStop = detachPrivateStreamLocked();
        }
        gateway.dispatchSessionStopTrigger(LOCAL_UI_ENDPOINT_ID, StopReason.USER_REQUESTED);
        if (closingSid != null) {
            gateway.closeSession(closingSid);
        }
        if (streamToStop != null) {
            streamToStop.stopMediaStream();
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
    public void setVoiceTurnPolicy(@NonNull VoiceTurnPolicy turnPolicy) {
        Objects.requireNonNull(turnPolicy, "turnPolicy");
        switchingTurnPolicyInProgress = true;
        try {
            callbacks.onPersistTurnPolicy(turnPolicy);
        } finally {
            switchingTurnPolicyInProgress = false;
        }
        String gatewayLastSid = gateway.activeOrLastSessionId();
        String sid;
        boolean shouldDispatch;
        synchronized (stateLock) {
            sid = resolveActiveOrTrackedSessionIdLocked(gatewayLastSid);
            shouldDispatch = sid != null && turnPolicy != lastDispatchedTurnPolicy;
            if (shouldDispatch) {
                lastDispatchedTurnPolicy = turnPolicy;
            }
        }
        if (shouldDispatch) {
            gateway.sendSetTurnPolicy(sid, turnPolicy);
        }
    }

    @Override
    public void setMessageTiming(@NonNull AiMessageTiming timing) {
        Objects.requireNonNull(timing, "timing");
        AgentRealtimeMode nextMode = timing.toRealtimeMode();
        String gatewayLastSid = gateway.activeOrLastSessionId();
        String sid;
        boolean shouldDispatch;
        synchronized (stateLock) {
            sid = resolveActiveOrTrackedSessionIdLocked(gatewayLastSid);
            shouldDispatch = sid != null && nextMode != lastDispatchedMode;
            if (shouldDispatch) {
                lastDispatchedMode = nextMode;
            }
        }
        if (shouldDispatch) {
            gateway.sendSwitchMode(sid, nextMode, null);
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
        String gatewayLastSid = gateway.activeOrLastSessionId();
        String sid;
        String origin;
        synchronized (stateLock) {
            sid = resolveActiveOrTrackedSessionIdLocked(gatewayLastSid);
            origin = lastExplicitStartEndpointId != null ? lastExplicitStartEndpointId : LOCAL_UI_ENDPOINT_ID;
        }
        if (sid != null) {
            gateway.sendActivityEnd(sid, origin, null, false);
        }
    }

    @Override
    public void beginInstantMessage() {
        String gatewayLastSid = gateway.activeOrLastSessionId();
        String sid;
        synchronized (stateLock) {
            lastExplicitStartEndpointId = LOCAL_UI_ENDPOINT_ID;
            sid = resolveActiveOrTrackedSessionIdLocked(gatewayLastSid);
        }
        if (sid != null) {
            gateway.sendActivityStart(sid, LOCAL_UI_ENDPOINT_ID, null, true);
        }
    }

    @Override
    public void commitInstantMessage() {
        String gatewayLastSid = gateway.activeOrLastSessionId();
        String sid;
        String origin;
        synchronized (stateLock) {
            sid = resolveActiveOrTrackedSessionIdLocked(gatewayLastSid);
            origin = lastExplicitStartEndpointId != null ? lastExplicitStartEndpointId : LOCAL_UI_ENDPOINT_ID;
        }
        if (sid != null) {
            gateway.sendActivityEnd(sid, origin, null, false);
        }
    }

    @Override
    public void cancelInstantMessage() {
        String gatewayLastSid = gateway.activeOrLastSessionId();
        String sid;
        String origin;
        synchronized (stateLock) {
            sid = resolveActiveOrTrackedSessionIdLocked(gatewayLastSid);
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
        if (source == AiAudioInputSource.MUTED) {
            // 闭麦与输入源严格正交：不得覆盖 selectedInputSource（保留 BLUETOOTH_DEVICE / PHONE_MIC 选择）。
            setVoiceMuted(true);
            return;
        }
        selectedInputSource = source;
        setVoiceMuted(false);
        AgentEndpointPort privateEndpoint = federation.findConnectedPrivateStreamNode();
        boolean usePrivateStream = source == AiAudioInputSource.BLUETOOTH_DEVICE && privateEndpoint != null;

        AgentEndpointPort streamToStop = null;
        String gatewayLastSid = gateway.activeOrLastSessionId();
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
            sid = resolveActiveOrTrackedSessionIdLocked(gatewayLastSid);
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
        String gatewayLastSid = gateway.activeOrLastSessionId();
        String sid;
        synchronized (stateLock) {
            lastDispatchedVoiceModelKey = key;
            sid = resolveActiveOrTrackedSessionIdLocked(gatewayLastSid);
        }
        if (sid != null) {
            gateway.sendSwitchModel(sid, model, resolvedModelId);
        }
    }

    /**
     * 响应单一设置数据源（{@code AiSettingsRepository}）的语音服务商、实时子模型或默认交流模式变更，
     * 确保从「AI 模型配置」或「AI 对话」等任意入口修改后，当前在途/后台光球实时会话立即热切生效。
     */
    public void onVoiceSettingsChanged(@NonNull AiSettings previous, @NonNull AiSettings next) {
        Objects.requireNonNull(previous, "previous");
        Objects.requireNonNull(next, "next");
        String gatewayRunningSid = gateway.activeRunningSessionId();

        AiVoiceModel prevModel = previous.voice().model();
        String prevResolved = previous.voice().resolvedRealtimeModel();
        AiVoiceModel nextModel = next.voice().model();
        String nextResolved = next.voice().resolvedRealtimeModel();
        boolean modelChanged = !switchingVoiceModelInProgress
                && (prevModel != nextModel || !Objects.equals(prevResolved, nextResolved));

        VoiceTurnPolicy prevTurnPolicy = previous.voice().turnPolicy();
        VoiceTurnPolicy nextTurnPolicy = next.voice().turnPolicy();
        boolean turnPolicyChanged = !switchingTurnPolicyInProgress && prevTurnPolicy != nextTurnPolicy;

        String modelSid = null;
        String turnPolicySid = null;
        String modeSid = null;
        AgentRealtimeMode nextMode = null;
        String key = nextModel.id() + ":" + nextResolved;
        synchronized (stateLock) {
            AgentEndpointPort primary = resolvePrimaryNodeLocked();
            boolean wearableProfile = primary != null && primary.dispatchProfile().retainAmbientOnUiRelease();
            AiMessageTiming prevTiming = previous.voice().messageTimingForWearable(wearableProfile);
            AiMessageTiming nextTiming = next.voice().messageTimingForWearable(wearableProfile);
            boolean timingChanged = prevTiming != nextTiming;

            if (!modelChanged && !turnPolicyChanged && !timingChanged) {
                return;
            }
            String sid = resolveRunningSessionIdLocked(gatewayRunningSid);
            if (sid == null) {
                return;
            }
            if (modelChanged && !key.equals(lastDispatchedVoiceModelKey)) {
                lastDispatchedVoiceModelKey = key;
                modelSid = sid;
            }
            if (turnPolicyChanged && nextTurnPolicy != lastDispatchedTurnPolicy) {
                lastDispatchedTurnPolicy = nextTurnPolicy;
                turnPolicySid = sid;
            }
            if (timingChanged) {
                AgentRealtimeMode candidate = nextTiming.toRealtimeMode();
                if (candidate != lastDispatchedMode) {
                    lastDispatchedMode = candidate;
                    modeSid = sid;
                    nextMode = candidate;
                }
            }
        }
        if (modelSid != null) {
            AppLog.i("AgentSessionOrchestrator",
                    "Voice model setting changed while session active -> hot-switching sid=" + modelSid
                            + " model=" + nextModel.id() + ":" + nextResolved);
            gateway.sendSwitchModel(modelSid, nextModel, nextResolved);
        }
        if (turnPolicySid != null) {
            AppLog.i("AgentSessionOrchestrator",
                    "Voice turnPolicy changed while session active -> hot-syncing sid=" + turnPolicySid
                            + " turnPolicy=" + nextTurnPolicy.name());
            gateway.sendSetTurnPolicy(turnPolicySid, nextTurnPolicy);
        }
        if (modeSid != null && nextMode != null) {
            AppLog.i("AgentSessionOrchestrator",
                    "Voice messageTiming changed while session active -> hot-syncing sid=" + modeSid
                            + " mode=" + nextMode.name());
            gateway.sendSwitchMode(modeSid, nextMode, null);
        }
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
        String gatewayRunningSid = gateway.activeRunningSessionId();
        String existingSidToSignal = null;
        OpenCommand openCommand = null;

        synchronized (stateLock) {
            lastExplicitStartEndpointId = endpointId;
            String existingSid = resolveRunningSessionIdLocked(gatewayRunningSid);
            if (existingSid != null) {
                existingSidToSignal = existingSid;
            } else if (allowEphemeral && endpoint != null) {
                boolean usePrivate = endpoint.audioTransportMode() == AiAudioTransportMode.DEVICE_PRIVATE_STREAM;
                setOwnershipLocked(SessionOwnership.DEVICE_SINGLE_TURN, "physical_activity_start");
                sessionObservedActive = false;
                lastDispatchedMode = AgentRealtimeMode.SINGLE_TURN_QA;
                lastDispatchedTurnPolicy = VoiceTurnPolicy.TURN_BY_TURN;
                if (usePrivate) {
                    activePrivateStreamEndpoint = endpoint;
                }
                openCommand = new OpenCommand(
                        usePrivate ? endpoint : null,
                        usePrivate,
                        false,
                        VoiceTurnPolicy.TURN_BY_TURN,
                        AgentRealtimeMode.SINGLE_TURN_QA,
                        null,
                        16_000);
            }
        }
        if (existingSidToSignal != null) {
            gateway.sendActivityStart(existingSidToSignal, endpointId, turnToken, true);
            return;
        }
        if (openCommand != null) {
            String newSid = gateway.openSession(openCommand);
            synchronized (stateLock) {
                if (trackedSessionId == null) {
                    trackedSessionId = newSid;
                }
            }
            gateway.sendActivityStart(newSid, endpointId, turnToken, true);
        }
    }

    public void onPhysicalActivityEnd(
            @NonNull String endpointId,
            boolean standaloneAudio,
            @Nullable String turnToken) {
        String gatewayLastSid = gateway.activeOrLastSessionId();
        boolean shouldAutoClose;
        String sid;
        synchronized (stateLock) {
            shouldAutoClose = ownership == SessionOwnership.DEVICE_SINGLE_TURN && !fullScreenCallAttached;
            sid = resolveActiveOrTrackedSessionIdLocked(gatewayLastSid);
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
        String gatewayRunningSid = gateway.activeRunningSessionId();
        String existingSidToSignal = null;
        OpenCommand openCommand = null;

        synchronized (stateLock) {
            lastExplicitStartEndpointId = endpointId;
            String existingSid = resolveRunningSessionIdLocked(gatewayRunningSid);
            if (existingSid != null) {
                existingSidToSignal = existingSid;
            } else {
                boolean usePrivate = endpoint != null
                        && endpoint.audioTransportMode() == AiAudioTransportMode.DEVICE_PRIVATE_STREAM;
                boolean attachVisual = endpoint != null && endpoint.isVisualStreamActive();
                VoiceTurnPolicy turnPolicy = configuredInteractiveTurnPolicy();
                setOwnershipLocked(SessionOwnership.HOST_CALL, "hybrid_wakeup_accepted");
                sessionObservedActive = false;
                lastDispatchedMode = AgentRealtimeMode.INTERACTIVE_CALL;
                lastDispatchedTurnPolicy = turnPolicy;
                if (usePrivate && endpoint != null) {
                    activePrivateStreamEndpoint = endpoint;
                }
                openCommand = new OpenCommand(
                        usePrivate ? endpoint : null,
                        usePrivate,
                        attachVisual,
                        turnPolicy,
                        AgentRealtimeMode.INTERACTIVE_CALL,
                        preRollPcm16,
                        sampleRateHz);
            }
        }
        if (existingSidToSignal != null) {
            gateway.sendActivityStart(existingSidToSignal, endpointId, null, true);
            return;
        }
        if (openCommand != null) {
            String newSid = gateway.openSession(openCommand);
            synchronized (stateLock) {
                if (trackedSessionId == null) {
                    trackedSessionId = newSid;
                }
            }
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
        boolean globalEnabled = active && gateway.isGlobalEnabled();
        String gatewayRunningSid = gateway.activeRunningSessionId();
        String gatewayLastSid = active ? null : gateway.activeOrLastSessionId();

        String switchModeSid = null;
        AgentRealtimeMode switchMode = null;
        String switchAudioRouteSid = null;
        String attachVisualSid = null;
        String detachVisualSid = null;
        OpenCommand openCommand = null;
        String closingSid = null;

        synchronized (stateLock) {
            if (active) {
                federation.markActiveTrigger(endpoint.endpointId());
                String existingSid = resolveRunningSessionIdLocked(gatewayRunningSid);
                if (existingSid != null) {
                    activeAmbientEndpoint = endpoint;
                    activePrivateStreamEndpoint = endpoint;
                    if (ownership == SessionOwnership.NONE || ownership == SessionOwnership.DEVICE_SINGLE_TURN) {
                        setOwnershipLocked(SessionOwnership.DEVICE_AMBIENT, "ambient_stream_active");
                        AgentRealtimeMode desiredAmbientMode = configuredSessionMode(true);
                        if (lastDispatchedMode != desiredAmbientMode) {
                            lastDispatchedMode = desiredAmbientMode;
                            switchModeSid = existingSid;
                            switchMode = desiredAmbientMode;
                        }
                    }
                    if (selectedInputSource == AiAudioInputSource.BLUETOOTH_DEVICE) {
                        switchAudioRouteSid = existingSid;
                    }
                    if (hasVideo) {
                        attachVisualSid = existingSid;
                    } else {
                        detachVisualSid = existingSid;
                    }
                } else if (globalEnabled) {
                    VoiceTurnPolicy turnPolicy = configuredInteractiveTurnPolicy();
                    AgentRealtimeMode ambientMode = configuredSessionMode(true);
                    activeAmbientEndpoint = endpoint;
                    activePrivateStreamEndpoint = endpoint;
                    setOwnershipLocked(SessionOwnership.DEVICE_AMBIENT, "ambient_stream_open");
                    sessionObservedActive = false;
                    lastDispatchedMode = ambientMode;
                    lastDispatchedTurnPolicy = turnPolicy;
                    openCommand = new OpenCommand(
                            endpoint,
                            true,
                            hasVideo,
                            turnPolicy,
                            ambientMode,
                            null,
                            16_000);
                }
            } else {
                if (activeAmbientEndpoint == endpoint) {
                    activeAmbientEndpoint = null;
                }
                if (!fullScreenCallAttached && ownership != SessionOwnership.DEVICE_SINGLE_TURN) {
                    setOwnershipLocked(SessionOwnership.NONE, "ambient_stream_stopped");
                    sessionObservedActive = false;
                    activePrivateStreamEndpoint = null;
                    lastDispatchedTurnPolicy = null;
                    lastDispatchedMode = null;
                    closingSid = resolveActiveOrTrackedSessionIdLocked(gatewayLastSid);
                    trackedSessionId = null;
                } else {
                    detachVisualSid = resolveRunningSessionIdLocked(gatewayRunningSid);
                }
            }
        }

        if (switchModeSid != null && switchMode != null) {
            gateway.sendSwitchMode(switchModeSid, switchMode, null);
        }
        if (switchAudioRouteSid != null) {
            gateway.sendSwitchAudioRoute(switchAudioRouteSid, endpoint, true);
        }
        if (attachVisualSid != null) {
            gateway.sendAttachVisual(attachVisualSid, endpoint);
        }
        if (detachVisualSid != null) {
            gateway.sendDetachVisual(detachVisualSid, endpoint);
        }
        if (openCommand != null) {
            String openedSid = gateway.openSession(openCommand);
            synchronized (stateLock) {
                if (trackedSessionId == null) {
                    trackedSessionId = openedSid;
                }
            }
        }
        if (closingSid != null) {
            gateway.closeSession(closingSid);
        }
    }

    private void handleExplicitSessionStart(@NonNull AgentEndpointPort endpoint, boolean singleTurn) {
        if (!gateway.isGlobalEnabled()) {
            return;
        }
        String gatewayRunningSid = gateway.activeRunningSessionId();
        String existingSidToSignal = null;
        OpenCommand openCommand = null;

        synchronized (stateLock) {
            lastExplicitStartEndpointId = endpoint.endpointId();
            String existingSid = resolveRunningSessionIdLocked(gatewayRunningSid);
            if (existingSid != null) {
                existingSidToSignal = existingSid;
            } else {
                boolean usePrivate = endpoint.audioTransportMode() == AiAudioTransportMode.DEVICE_PRIVATE_STREAM;
                AgentRealtimeMode mode = singleTurn
                        ? AgentRealtimeMode.SINGLE_TURN_QA
                        : AgentRealtimeMode.INTERACTIVE_CALL;
                VoiceTurnPolicy turnPolicy = singleTurn
                        ? VoiceTurnPolicy.TURN_BY_TURN
                        : configuredInteractiveTurnPolicy();
                setOwnershipLocked(
                        singleTurn ? SessionOwnership.DEVICE_SINGLE_TURN : SessionOwnership.HOST_CALL,
                        singleTurn ? "explicit_single_turn_start" : "explicit_session_start");
                sessionObservedActive = false;
                lastDispatchedMode = mode;
                lastDispatchedTurnPolicy = turnPolicy;
                if (usePrivate) {
                    activePrivateStreamEndpoint = endpoint;
                }
                openCommand = new OpenCommand(
                        usePrivate ? endpoint : null,
                        usePrivate,
                        false,
                        turnPolicy,
                        mode,
                        null,
                        16_000);
            }
        }
        if (existingSidToSignal != null) {
            gateway.sendActivityStart(existingSidToSignal, endpoint.endpointId(), null, true);
            return;
        }
        if (openCommand != null) {
            String openedSid = gateway.openSession(openCommand);
            synchronized (stateLock) {
                if (trackedSessionId == null) {
                    trackedSessionId = openedSid;
                }
            }
        }
    }

    private void handleExplicitSessionStop(@NonNull String endpointId) {
        String gatewayRunningSid = gateway.activeRunningSessionId();
        boolean shouldAutoClose;
        String sid;
        synchronized (stateLock) {
            shouldAutoClose = ownership == SessionOwnership.DEVICE_SINGLE_TURN && !fullScreenCallAttached;
            sid = resolveRunningSessionIdLocked(gatewayRunningSid);
        }
        if (sid != null) {
            gateway.sendActivityEnd(sid, endpointId, null, shouldAutoClose);
        }
    }

    private void handleEndpointDisconnected(
            @NonNull AgentEndpointPort endpoint,
            @NonNull DeviceNodeFederation.NodeHandoff handoff) {
        String gatewayRunningSid = gateway.activeRunningSessionId();
        String gatewayLastSid = gateway.activeOrLastSessionId();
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
                handoffSid = resolveRunningSessionIdLocked(gatewayRunningSid);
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
                    lastDispatchedTurnPolicy = null;
                    lastDispatchedMode = null;
                    closingSid = resolveActiveOrTrackedSessionIdLocked(gatewayLastSid);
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
        String sid = trackedSessionId;
        if (sid != null) {
            return sid;
        }
        return gateway.activeOrLastSessionId();
    }

    @Nullable
    private String resolveRunningSessionIdLocked(@Nullable String gatewayRunningSid) {
        if (trackedSessionId != null) {
            return trackedSessionId;
        }
        if (gatewayRunningSid != null) {
            trackedSessionId = gatewayRunningSid;
            return gatewayRunningSid;
        }
        return null;
    }

    @Nullable
    private String resolveActiveOrTrackedSessionIdLocked(@Nullable String gatewayLastSid) {
        if (trackedSessionId != null) {
            return trackedSessionId;
        }
        return gatewayLastSid;
    }

    private void startStandbyVadFeed(@NonNull AgentEndpointPort endpoint) {
        String gatewayRunningSid = gateway.activeRunningSessionId();
        synchronized (stateLock) {
            if (resolveRunningSessionIdLocked(gatewayRunningSid) != null) {
                return;
            }
        }
        stopStandbyVadFeed();
        if (endpoint.audioTransportMode() == AiAudioTransportMode.DEVICE_PRIVATE_STREAM) {
            standbyVadAudioSub = gateway.subscribeStandbyAudio(endpoint, (pcm, rate) ->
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
    private VoiceTurnPolicy configuredInteractiveTurnPolicy() {
        AiSettings loaded = safeSettings();
        return loaded.voice().turnPolicy();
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
