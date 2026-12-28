package com.ggec.iot.provider.biz_ggec_record.device;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.model.AiAudioTransportMode;
import com.ggec.iot.domain.ai.model.AiToolResult;
import com.ggec.iot.domain.ai.model.AiToolSpec;
import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.ggec.iot.domain.device.port.Subscription;
import com.yovo.biz_ggec_record.api.RecordControl;
import com.yovo.biz_ggec_record.api.RecordRuntime;
import com.yovo.biz_ggec_record.api.YoRecordClient;
import com.yovo.biz_ggec_record.model.RecordPhotoFailure;

import java.util.List;
import java.util.Objects;
import java.util.Set;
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
    public static final String TOOL_TAKE_PHOTO = "take_photo";
    private static final int ERR_NOT_READY = 16;

    private static final AiToolSpec TAKE_PHOTO_SPEC = new AiToolSpec(
            TOOL_TAKE_PHOTO,
            "Capture or retrieve the latest photo from the connected wearable camera so you can see what is in front of the user.",
            AiToolSpec.EMPTY_OBJECT_SCHEMA,
            AiToolSpec.Category.MEDIA_PERCEPTION,
            AiToolSpec.ExecutionClass.INTERACTIVE_TURN,
            AiToolSpec.RiskTier.READ_ONLY,
            true,
            false,
            false,
            12_000L,
            true);

    private static final List<AiToolSpec> TOOLS = List.of(TAKE_PHOTO_SPEC);

    private final RecordRuntime runtime;
    private final YoRecordClient client;
    private final CopyOnWriteArrayList<PcmConsumer> audioConsumers = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<ImageConsumer> imageConsumers = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<Consumer<EndpointEvent>> eventListeners = new CopyOnWriteArrayList<>();

    private final Object vadStateLock = new Object();
    private volatile boolean hostOnline = true;
    private volatile boolean hostAiEnabled = true;
    private volatile boolean lastReadyNotified;
    private volatile Boolean lastAmbientAudioActive;
    private volatile Boolean lastAmbientVisualActive;
    @androidx.annotation.Nullable
    private Integer activePhysicalVadSessionId;
    private boolean lastPhysicalVadStandalone;

    private final YoRecordClient.AiAudioStreamListener pcmBridge = (pcm16Mono, sampleRateHz) -> {
        for (PcmConsumer consumer : audioConsumers) {
            consumer.onPcm16(pcm16Mono, sampleRateHz);
        }
    };
    private final YoRecordClient.AiImageStreamListener imageBridge = (jpegBytes, timestampMs) -> {
        for (ImageConsumer consumer : imageConsumers) {
            consumer.onJpeg(jpegBytes, timestampMs);
        }
    };
    private final RecordControl.EventListener eventBridge = this::onRecordEvent;
    private final RecordControl.Listener connectionBridge = new RecordControl.Listener() {
        @Override
        public void onConnectionChanged(
                @NonNull RecordControl.State state,
                @androidx.annotation.Nullable RecordControl.Failure failure) {
            if (state == RecordControl.State.READY) {
                if (!lastReadyNotified) {
                    lastReadyNotified = true;
                    dispatchEvent(new EndpointEvent.Connected());
                }
            } else if (state == RecordControl.State.DISCONNECTED) {
                if (lastReadyNotified) {
                    lastReadyNotified = false;
                    resetEndpointState();
                    dispatchEvent(new EndpointEvent.Disconnected());
                }
            }
        }
    };

    public RecordAgentEndpoint(@NonNull RecordRuntime runtime) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.client = runtime.client();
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
    public List<AiToolSpec> tools() {
        return TOOLS;
    }

    @Override
    public void executeTool(
            @NonNull String name,
            @NonNull String argumentsJson,
            @NonNull Consumer<AiToolResult> callback) {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(callback, "callback");
        if (!TOOL_TAKE_PHOTO.equals(name)) {
            callback.accept(AiToolResult.error("UNSUPPORTED_TOOL", "Unsupported device tool: " + name));
            return;
        }
        client.captureLatestPhoto(new YoRecordClient.RecordPhotoCallback() {
            @Override
            public void onPhoto(@NonNull byte[] jpegBytes, long capturedAtMs) {
                callback.accept(AiToolResult.okWithImage(
                        "{\"ok\":true,\"capturedAtMs\":" + capturedAtMs
                                + ",\"note\":\"Latest photo from the wearable camera has been attached.\"}",
                        jpegBytes,
                        "image/jpeg"));
            }

            @Override
            public void onFailure(@NonNull RecordPhotoFailure failure, @NonNull String detail) {
                callback.accept(AiToolResult.error(failure.name(), detail));
            }
        });
    }

    @NonNull
    @Override
    public Subscription subscribeAudioStream(@NonNull PcmConsumer consumer) {
        Objects.requireNonNull(consumer, "consumer");
        boolean wasEmpty = audioConsumers.isEmpty();
        audioConsumers.addIfAbsent(consumer);
        if (wasEmpty) {
            client.setAiAudioStreamListener(pcmBridge);
        }
        return () -> {
            audioConsumers.remove(consumer);
            if (audioConsumers.isEmpty()) {
                client.setAiAudioStreamListener(null);
            }
        };
    }

    @NonNull
    @Override
    public Subscription subscribeImageStream(@NonNull ImageConsumer consumer) {
        Objects.requireNonNull(consumer, "consumer");
        boolean wasEmpty = imageConsumers.isEmpty();
        imageConsumers.addIfAbsent(consumer);
        if (wasEmpty) {
            client.setAiImageStreamListener(imageBridge);
        }
        return () -> {
            imageConsumers.remove(consumer);
            if (imageConsumers.isEmpty()) {
                client.setAiImageStreamListener(null);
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
        synchronized (vadStateLock) {
            activePhysicalVadSessionId = null;
            lastPhysicalVadStandalone = false;
        }
        // 对齐固件 pendant_proto_ai.c §3.8：若当前存在设备端发起的 AI 会话，必须下发 CmdAiSessionEnd(5)
        // 通知固件停掉独立音频采集并切回 IDLE；否则仅停止宿主拉起的 AV 流。
        if (client.aiSessionState().isInSession()) {
            client.endAiSession();
        } else {
            client.stopAppAiStream();
        }
    }

    @Override
    public void syncHostNetworkState(boolean online) {
        this.hostOnline = online;
        client.sendPhoneNetworkState(online);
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
        if (client.isReady()) {
            client.refreshAiEnable();
        }
    }

    public void close() {
        lastReadyNotified = false;
        resetEndpointState();
        audioConsumers.clear();
        imageConsumers.clear();
        eventListeners.clear();
        client.setAiAudioStreamListener(null);
        client.setAiImageStreamListener(null);
        runtime.unwatch(connectionBridge);
        runtime.unwatchEvents(eventBridge);
    }

    private void resetEndpointState() {
        synchronized (vadStateLock) {
            activePhysicalVadSessionId = null;
            lastPhysicalVadStandalone = false;
        }
        lastAmbientAudioActive = null;
        lastAmbientVisualActive = null;
    }

    private void dispatchEvent(@NonNull EndpointEvent event) {
        for (Consumer<EndpointEvent> listener : eventListeners) {
            listener.accept(event);
        }
    }

    private void onRecordEvent(@NonNull RecordControl.Event event) {
        EndpointEvent mapped = null;
        if (event instanceof RecordControl.Event.AiSessionOpenRequested open) {
            // 私有协议 CmdAiSessionOpen（3s 超时 ACK/NCK 与 av_type=0/1 语义）完全收口在 Biz 层，
            // 对外统一投影为标准「设备物理 VAD 信号」供 Agent 唤醒/即时消息层消费，绝不泄漏私有协议。
            if (!hostOnline || !hostAiEnabled) {
                client.rejectAiSessionOpen(ERR_NOT_READY);
                return;
            }
            client.acceptAiSessionOpen();
            boolean standaloneAudio = open.avType() == 0;
            String token = "pendant:" + open.sessionId();
            synchronized (vadStateLock) {
                activePhysicalVadSessionId = open.sessionId();
                lastPhysicalVadStandalone = standaloneAudio;
            }
            mapped = new EndpointEvent.PhysicalVadChanged(true, 1.0f, standaloneAudio, token);
        } else if (event instanceof RecordControl.Event.AiSessionStopRequested stop) {
            boolean standalone;
            String token = "pendant:" + stop.sessionId();
            synchronized (vadStateLock) {
                if (activePhysicalVadSessionId != null && activePhysicalVadSessionId != stop.sessionId()) {
                    // 忽略旧回合乱序或滞后的 Stop 信号，防止误提交当前活跃物理 VAD 回合
                    return;
                }
                standalone = lastPhysicalVadStandalone;
                activePhysicalVadSessionId = null;
                lastPhysicalVadStandalone = false;
            }
            mapped = new EndpointEvent.PhysicalVadChanged(false, 0.0f, standalone, token);
        } else if (event instanceof RecordControl.Event.AiEnableChanged enable) {
            hostAiEnabled = enable.enabled();
            mapped = new EndpointEvent.GlobalAiEnableSynced(enable.enabled());
        } else if (event instanceof RecordControl.Event.AvStatusChanged av) {
            boolean active = av.status().status() == 1 || av.status().status() == 2;
            boolean hasVideo = active && av.status().avType() == 0;
            if (Boolean.valueOf(active).equals(lastAmbientAudioActive)
                    && Boolean.valueOf(hasVideo).equals(lastAmbientVisualActive)) {
                return;
            }
            lastAmbientAudioActive = active;
            lastAmbientVisualActive = hasVideo;
            mapped = new EndpointEvent.AmbientStreamChanged(active, hasVideo);
        } else if (event instanceof RecordControl.Event.AiSessionDisconnected) {
            boolean shouldEmit = lastReadyNotified;
            lastReadyNotified = false;
            resetEndpointState();
            if (shouldEmit) {
                mapped = new EndpointEvent.Disconnected();
            }
        }
        if (mapped == null) {
            return;
        }
        dispatchEvent(mapped);
    }
}
