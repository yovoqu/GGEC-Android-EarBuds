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

import java.util.List;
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
    public static final String TOOL_TAKE_PHOTO = "take_photo";
    private static final int ERR_NOT_READY = 16;

    private static final AiToolSpec TAKE_PHOTO_SPEC = new AiToolSpec(
            TOOL_TAKE_PHOTO,
            "Capture or retrieve the latest photo from the connected wearable camera so you can see what is in front of the user.",
            AiToolSpec.EMPTY_OBJECT_SCHEMA);

    private static final List<AiToolSpec> TOOLS = List.of(TAKE_PHOTO_SPEC);

    private final RecordRuntime runtime;
    private final YoRecordClient client;
    private final CopyOnWriteArrayList<PcmConsumer> audioConsumers = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<ImageConsumer> imageConsumers = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<Consumer<EndpointEvent>> eventListeners = new CopyOnWriteArrayList<>();

    private volatile boolean hostOnline = true;
    private volatile boolean hostAiEnabled = true;
    private volatile Boolean lastAmbientAudioActive;
    private volatile Boolean lastAmbientVisualActive;
    private volatile boolean lastPhysicalVadStandalone;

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

    public RecordAgentEndpoint(@NonNull RecordRuntime runtime) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.client = runtime.client();
        this.client.setManualAiSessionOpenReply(true);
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
            callback.accept(AiToolResult.error("Unsupported device tool: " + name));
            return;
        }
        client.captureLatestAiPhoto(new YoRecordClient.AiPhotoCallback() {
            @Override
            public void onPhoto(@NonNull byte[] jpegBytes) {
                callback.accept(AiToolResult.okWithImage(
                        "{\"ok\":true,\"note\":\"Latest photo from the wearable camera has been attached.\"}",
                        jpegBytes,
                        "image/jpeg"));
            }

            @Override
            public void onFailure(@NonNull String reason) {
                callback.accept(AiToolResult.error(reason));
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
        lastAmbientAudioActive = null;
        lastAmbientVisualActive = null;
        audioConsumers.clear();
        imageConsumers.clear();
        eventListeners.clear();
        client.setAiAudioStreamListener(null);
        client.setAiImageStreamListener(null);
        runtime.unwatchEvents(eventBridge);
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
            lastPhysicalVadStandalone = standaloneAudio;
            mapped = new EndpointEvent.PhysicalVadChanged(true, 1.0f, standaloneAudio);
        } else if (event instanceof RecordControl.Event.AiSessionStopRequested) {
            mapped = new EndpointEvent.PhysicalVadChanged(false, 0.0f, lastPhysicalVadStandalone);
            lastPhysicalVadStandalone = false;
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
            lastAmbientAudioActive = null;
            lastAmbientVisualActive = null;
            mapped = new EndpointEvent.Disconnected();
        }
        if (mapped == null) {
            return;
        }
        for (Consumer<EndpointEvent> listener : eventListeners) {
            listener.accept(mapped);
        }
    }
}
