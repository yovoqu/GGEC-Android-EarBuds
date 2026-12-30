package com.ggec.iot.provider.biz_ggec_record.device;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.model.AiAudioTransportMode;
import com.ggec.iot.domain.diagnostics.AppFault;
import com.ggec.iot.domain.diagnostics.AppLog;
import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.ggec.iot.domain.device.port.Subscription;
import com.ggec.iot.domain.device.skill.DomainDeviceSkill;
import com.yovo.biz_ggec_record.api.RecordControl;
import com.yovo.biz_ggec_record.api.RecordRuntime;
import com.yovo.biz_ggec_record.api.YoRecordClient;

import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 录播穿戴终端（biz_ggec_record）的 {@link AgentEndpointPort} 自治适配器：
 * <ul>
 *   <li>私有协议完全收口在内部：{@code CmdAiSessionOpen} 的 3s ACK/NCK、{@code av_type}、{@code CmdNetwork}、
 *       {@code CmdAiEnable} 全部在此自治处理，绝不泄漏至通用 AI 层；</li>
 *   <li>对外仅发射标准 {@link EndpointEvent} 与 PCM16/JPEG 媒体流。</li>
 * </ul>
 */
public final class RecordAgentEndpoint implements AgentEndpointPort {

    public static final String ENDPOINT_ID = "endpoint.record_wearable";
    private static final int ERR_NOT_READY = 16;
    private static final long REFRESH_AI_ENABLE_COOLDOWN_MS = 1_500L;
    private static final long REFRESH_AI_ENABLE_IN_FLIGHT_TIMEOUT_MS = 3_000L;

    private final RecordRuntime runtime;
    private final YoRecordClient client;
    private final DomainDeviceSkill deviceSkill;
    private final CopyOnWriteArrayList<PcmConsumer> audioConsumers = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<ImageConsumer> imageConsumers = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<Consumer<EndpointEvent>> eventListeners = new CopyOnWriteArrayList<>();

    private final Object stateLock = new Object();
    private final Object listenerLock = new Object();
    private volatile boolean hostOnline = true;
    private volatile boolean hostAiEnabled = true;
    private boolean lastReadyNotified;
    @androidx.annotation.Nullable
    private Boolean lastAmbientAudioActive;
    @androidx.annotation.Nullable
    private Boolean lastAmbientVisualActive;
    @androidx.annotation.Nullable
    private Integer activePhysicalVadSessionId;
    private boolean lastPhysicalVadStandalone;
    private boolean refreshAiEnableInFlight;
    private long lastRefreshAiEnableRequestMs;

    private final YoRecordClient.AiAudioStreamListener pcmBridge = (pcm16Mono, sampleRateHz) -> {
        for (PcmConsumer consumer : audioConsumers) {
            try {
                consumer.onPcm16(pcm16Mono, sampleRateHz);
            } catch (RuntimeException ex) {
                AppLog.w("RecordAgentEndpoint", "Audio consumer failed", ex);
            }
        }
    };
    private final YoRecordClient.AiImageStreamListener imageBridge = (jpegBytes, timestampMs) -> {
        for (ImageConsumer consumer : imageConsumers) {
            try {
                consumer.onJpeg(jpegBytes, timestampMs);
            } catch (RuntimeException ex) {
                AppLog.w("RecordAgentEndpoint", "Image consumer failed", ex);
            }
        }
    };
    private final RecordControl.EventListener eventBridge = this::onRecordEvent;
    private final RecordControl.Listener connectionBridge = new RecordControl.Listener() {
        @Override
        public void onConnectionChanged(
                @NonNull RecordControl.State state,
                @androidx.annotation.Nullable RecordControl.Failure failure) {
            EndpointEvent toEmit = null;
            if (state == RecordControl.State.READY) {
                synchronized (stateLock) {
                    if (!lastReadyNotified) {
                        lastReadyNotified = true;
                        toEmit = new EndpointEvent.Connected();
                    }
                }
                if (toEmit != null) {
                    AppLog.stateTransition("RecordAgentEndpoint", "Link", "NOT_READY", "READY", null);
                }
            } else if (state == RecordControl.State.DISCONNECTED) {
                synchronized (stateLock) {
                    if (lastReadyNotified) {
                        lastReadyNotified = false;
                        resetEndpointStateLocked();
                        toEmit = new EndpointEvent.Disconnected();
                    }
                }
                if (toEmit != null) {
                    AppLog.stateTransition("RecordAgentEndpoint", "Link", "READY", "DISCONNECTED",
                            failure != null ? failure.name() : null);
                }
            }
            if (toEmit != null) {
                dispatchEvent(toEmit);
            }
        }
    };

    public RecordAgentEndpoint(@NonNull RecordRuntime runtime, @NonNull DomainDeviceSkill deviceSkill) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.client = runtime.client();
        this.deviceSkill = Objects.requireNonNull(deviceSkill, "deviceSkill");
        this.client.setManualAiSessionOpenReply(true);
        this.lastReadyNotified = this.client.isReady();
        this.runtime.watch(connectionBridge);
        this.runtime.watchEvents(eventBridge);
    }

    @NonNull
    @Override
    public String endpointId() {
        return ENDPOINT_ID;
    }

    @NonNull
    @Override
    public EndpointKind kind() {
        return EndpointKind.MULTIMODAL_WEARABLE;
    }

    @NonNull
    @Override
    public DispatchProfile dispatchProfile() {
        return DispatchProfile.AMBIENT_WEARABLE;
    }

    @NonNull
    @Override
    public AiAudioTransportMode audioTransportMode() {
        return AiAudioTransportMode.DEVICE_PRIVATE_STREAM;
    }

    @Override
    public boolean isConnected() {
        return client.isReady();
    }

    @Override
    public boolean supportsExplicitCommand() {
        return true;
    }

    @Override
    public boolean supportsContinuousAmbientStream() {
        return true;
    }

    @Override
    public boolean supportsHardwareVad() {
        return true;
    }

    @Override
    public boolean supportsVision() {
        return true;
    }

    @Override
    public boolean supportsDeviceAiSwitch() {
        return true;
    }

    @Override
    public boolean isAmbientStreamActive() {
        int status = client.avStatus().status();
        return status == 1 || status == 2;
    }

    @Override
    public boolean isVisualStreamActive() {
        return isAmbientStreamActive() && client.avStatus().avType() == 0;
    }

    @NonNull
    @Override
    public DomainDeviceSkill deviceSkill() {
        return deviceSkill;
    }

    @NonNull
    @Override
    public Subscription subscribeAudioStream(@NonNull PcmConsumer consumer) {
        Objects.requireNonNull(consumer, "consumer");
        synchronized (listenerLock) {
            boolean wasEmpty = audioConsumers.isEmpty();
            audioConsumers.addIfAbsent(consumer);
            if (wasEmpty) {
                client.setAiAudioStreamListener(pcmBridge);
            }
        }
        return () -> {
            synchronized (listenerLock) {
                audioConsumers.remove(consumer);
                if (audioConsumers.isEmpty()) {
                    client.setAiAudioStreamListener(null);
                }
            }
        };
    }

    @NonNull
    @Override
    public Subscription subscribeImageStream(@NonNull ImageConsumer consumer) {
        Objects.requireNonNull(consumer, "consumer");
        synchronized (listenerLock) {
            boolean wasEmpty = imageConsumers.isEmpty();
            imageConsumers.addIfAbsent(consumer);
            if (wasEmpty) {
                client.setAiImageStreamListener(imageBridge);
            }
        }
        return () -> {
            synchronized (listenerLock) {
                imageConsumers.remove(consumer);
                if (imageConsumers.isEmpty()) {
                    client.setAiImageStreamListener(null);
                }
            }
        };
    }

    @NonNull
    @Override
    public Subscription observeEvents(@NonNull Consumer<EndpointEvent> listener) {
        Objects.requireNonNull(listener, "listener");
        eventListeners.addIfAbsent(listener);
        return () -> eventListeners.remove(listener);
    }

    @Override
    public void startMediaStream() {
        client.startAppAiStream();
    }

    @Override
    public void stopMediaStream() {
        synchronized (stateLock) {
            activePhysicalVadSessionId = null;
            lastPhysicalVadStandalone = false;
        }
        // 对齐固件 pendant_proto_ai.c §3.8：若当前存在设备端发起的 AI 会话，必须下发 CmdAiSessionEnd(5)
        // 通知固件停掉独立音频采集并切回 IDLE；若环境 AV 流同时活跃（或仅存在宿主 AV 流），同步停掉 AV 流杜绝泄漏。
        boolean inSession = client.aiSessionState().isInSession();
        boolean ambientActive = isAmbientStreamActive();
        if (inSession) {
            client.endAiSession();
        }
        if (ambientActive || !inSession) {
            client.stopAppAiStream();
        }
    }

    @Override
    public void syncHostNetworkState(boolean online) {
        this.hostOnline = online;
        if (client.isReady()) {
            client.sendPhoneNetworkState(online);
        }
    }

    @Override
    public void syncHostAiEnable(boolean enabled) {
        this.hostAiEnabled = enabled;
        if (client.isReady()) {
            client.setAiEnable(enabled);
        }
    }

    @Override
    public void refreshEndpointAiEnable() {
        if (!client.isReady()) {
            return;
        }
        long now = System.currentTimeMillis();
        synchronized (stateLock) {
            long elapsed = now - lastRefreshAiEnableRequestMs;
            if (elapsed < REFRESH_AI_ENABLE_COOLDOWN_MS
                    || (refreshAiEnableInFlight && elapsed < REFRESH_AI_ENABLE_IN_FLIGHT_TIMEOUT_MS)) {
                return;
            }
            refreshAiEnableInFlight = true;
            lastRefreshAiEnableRequestMs = now;
        }
        client.refreshAiEnable();
    }

    public void close() {
        synchronized (stateLock) {
            lastReadyNotified = false;
            resetEndpointStateLocked();
        }
        synchronized (listenerLock) {
            audioConsumers.clear();
            imageConsumers.clear();
            client.setAiAudioStreamListener(null);
            client.setAiImageStreamListener(null);
        }
        eventListeners.clear();
        runtime.unwatch(connectionBridge);
        runtime.unwatchEvents(eventBridge);
    }

    private void resetEndpointStateLocked() {
        activePhysicalVadSessionId = null;
        lastPhysicalVadStandalone = false;
        lastAmbientAudioActive = null;
        lastAmbientVisualActive = null;
        refreshAiEnableInFlight = false;
        lastRefreshAiEnableRequestMs = 0L;
    }

    private void dispatchEvent(@NonNull EndpointEvent event) {
        for (Consumer<EndpointEvent> listener : eventListeners) {
            try {
                listener.accept(event);
            } catch (RuntimeException ex) {
                AppLog.w("RecordAgentEndpoint", "Event listener failed for " + event.getClass().getSimpleName(), ex);
            }
        }
    }

    private void onRecordEvent(@NonNull RecordControl.Event event) {
        EndpointEvent mapped = null;
        if (event instanceof RecordControl.Event.AiSessionOpenRequested open) {
            // 私有协议 CmdAiSessionOpen（3s 超时 ACK/NCK 与 av_type=0/1 语义）完全收口在 Biz 层，
            // 对外统一投影为标准「设备物理 VAD 信号」供 Agent 唤醒/即时消息层消费，绝不泄漏私有协议。
            if (!hostOnline || !hostAiEnabled) {
                AppLog.w("RecordAgentEndpoint", "Reject CmdAiSessionOpen sid=" + open.sessionId()
                        + " online=" + hostOnline + " aiEnabled=" + hostAiEnabled);
                AppFault.breadcrumb(AppFault.Domain.PROTOCOL, "RecordAgentEndpoint",
                        "reject_open online=" + hostOnline + " enabled=" + hostAiEnabled);
                client.rejectAiSessionOpen(ERR_NOT_READY);
                return;
            }
            AppLog.i("RecordAgentEndpoint", "Accept CmdAiSessionOpen sid=" + open.sessionId()
                    + " avType=" + open.avType());
            client.acceptAiSessionOpen();
            boolean standaloneAudio = open.avType() == 0;
            String token = "pendant:" + open.sessionId();
            synchronized (stateLock) {
                activePhysicalVadSessionId = open.sessionId();
                lastPhysicalVadStandalone = standaloneAudio;
            }
            mapped = new EndpointEvent.PhysicalVadChanged(true, 1.0f, standaloneAudio, token);
        } else if (event instanceof RecordControl.Event.AiSessionStopRequested stop) {
            boolean standalone;
            String token = "pendant:" + stop.sessionId();
            synchronized (stateLock) {
                if (activePhysicalVadSessionId != null && activePhysicalVadSessionId != stop.sessionId()) {
                    // 忽略旧回合乱序或滞后的 Stop 信号，防止误提交当前活跃物理 VAD 回合
                    return;
                }
                standalone = lastPhysicalVadStandalone;
                activePhysicalVadSessionId = null;
                lastPhysicalVadStandalone = false;
            }
            AppLog.i("RecordAgentEndpoint", "CmdAiSessionStop sid=" + stop.sessionId()
                    + " reason=" + stop.reason() + " standalone=" + standalone);
            mapped = new EndpointEvent.PhysicalVadChanged(false, 0.0f, standalone, token);
        } else if (event instanceof RecordControl.Event.AiSessionStatusChanged statusChanged) {
            if (statusChanged.status() == 0) {
                Integer clearedId;
                boolean standalone;
                synchronized (stateLock) {
                    clearedId = activePhysicalVadSessionId;
                    standalone = lastPhysicalVadStandalone;
                    activePhysicalVadSessionId = null;
                    lastPhysicalVadStandalone = false;
                }
                if (clearedId != null) {
                    AppLog.w("RecordAgentEndpoint", "AiSessionStatus=0 reconciled stale physical VAD sid=" + clearedId);
                    mapped = new EndpointEvent.PhysicalVadChanged(false, 0.0f, standalone, "pendant:" + clearedId);
                }
            }
        } else if (event instanceof RecordControl.Event.AiEnableChanged enable) {
            hostAiEnabled = enable.enabled();
            synchronized (stateLock) {
                refreshAiEnableInFlight = false;
            }
            mapped = new EndpointEvent.GlobalAiEnableSynced(enable.enabled());
        } else if (event instanceof RecordControl.Event.AvStatusChanged av) {
            boolean active = av.status().status() == 1 || av.status().status() == 2;
            boolean hasVideo = active && av.status().avType() == 0;
            synchronized (stateLock) {
                if (Boolean.valueOf(active).equals(lastAmbientAudioActive)
                        && Boolean.valueOf(hasVideo).equals(lastAmbientVisualActive)) {
                    return;
                }
                lastAmbientAudioActive = active;
                lastAmbientVisualActive = hasVideo;
            }
            mapped = new EndpointEvent.AmbientStreamChanged(active, hasVideo);
        } else if (event instanceof RecordControl.Event.AiSessionDisconnected) {
            // AI 逻辑会话断开绝不等价于 BLE 链路断开（工具注册仍有效）；仅清理遗留的物理 VAD 状态。
            Integer clearedId;
            boolean standalone;
            synchronized (stateLock) {
                clearedId = activePhysicalVadSessionId;
                standalone = lastPhysicalVadStandalone;
                activePhysicalVadSessionId = null;
                lastPhysicalVadStandalone = false;
            }
            if (clearedId != null) {
                AppLog.w("RecordAgentEndpoint", "AiSessionDisconnected cleared physical VAD sid=" + clearedId);
                mapped = new EndpointEvent.PhysicalVadChanged(false, 0.0f, standalone, "pendant:" + clearedId);
            }
        }
        if (mapped == null) {
            return;
        }
        dispatchEvent(mapped);
    }
}
