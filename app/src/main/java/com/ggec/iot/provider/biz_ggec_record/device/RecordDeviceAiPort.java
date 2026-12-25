package com.ggec.iot.provider.biz_ggec_record.device;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.model.AiAudioTransportMode;
import com.ggec.iot.domain.ai.model.AiToolResult;
import com.ggec.iot.domain.ai.model.AiToolSpec;
import com.ggec.iot.domain.device.port.DeviceAiPort;
import com.ggec.iot.domain.device.port.Subscription;
import com.yovo.biz_ggec_record.api.RecordControl;
import com.yovo.biz_ggec_record.api.RecordRuntime;
import com.yovo.biz_ggec_record.api.YoRecordClient;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * AI 吊坠（biz_ggec_record）的 {@link DeviceAiPort} 实现：
 * <ul>
 *   <li>音频流模式：{@link AiAudioTransportMode#DEVICE_PRIVATE_STREAM}（消费吊坠私有协议实时 PCM16）；</li>
 *   <li>设备工具：提供 {@code take_photo}，直接从 biz 侧 AV 流内存缓存取最近一张 JPEG；</li>
 *   <li>会话信令：桥接 {@code Biz.AI} §3.8 的打开/结束/状态/网络状态接口。</li>
 * </ul>
 */
public final class RecordDeviceAiPort implements DeviceAiPort {

    public static final String TOOL_TAKE_PHOTO = "take_photo";

    private static final AiToolSpec TAKE_PHOTO_SPEC = new AiToolSpec(
            TOOL_TAKE_PHOTO,
            "Capture or retrieve the latest photo from the user's AI pendant camera so you can see what is in front of them.",
            AiToolSpec.EMPTY_OBJECT_SCHEMA);

    private static final List<AiToolSpec> TOOLS = List.of(TAKE_PHOTO_SPEC);

    private final RecordRuntime runtime;
    private final YoRecordClient client;
    private final CopyOnWriteArrayList<PcmConsumer> audioConsumers = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<ImageConsumer> imageConsumers = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<Consumer<SessionEvent>> sessionListeners = new CopyOnWriteArrayList<>();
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

    public RecordDeviceAiPort(@NonNull RecordRuntime runtime) {
        this.runtime = Objects.requireNonNull(runtime, "runtime");
        this.client = runtime.client();
        this.runtime.watchEvents(eventBridge);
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
    public boolean isAvStreamActive() {
        int status = client.avStatus().status();
        return status == 1 || status == 2;
    }

    @Override
    public boolean isAvVideoEnabled() {
        return isAvStreamActive() && client.avStatus().avType() == 0;
    }

    @NonNull
    @Override
    public List<AiToolSpec> tools() {
        return TOOLS;
    }

    @Override
    public void executeTool(@NonNull String name,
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
                        "{\"ok\":true,\"note\":\"Latest photo from the AI pendant camera has been attached.\"}",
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
    public Subscription observeSessionEvents(@NonNull Consumer<SessionEvent> listener) {
        Objects.requireNonNull(listener, "listener");
        sessionListeners.addIfAbsent(listener);
        return () -> sessionListeners.remove(listener);
    }

    @Override
    public void setManualOpenReply(boolean manual) {
        client.setManualAiSessionOpenReply(manual);
    }

    @Override
    public void acceptSessionOpen() {
        client.acceptAiSessionOpen();
    }

    @Override
    public void rejectSessionOpen(int errorCode) {
        client.rejectAiSessionOpen(errorCode);
    }

    @Override
    public void endSession() {
        client.endAiSession();
    }

    @Override
    public void startAppStream() {
        client.startAppAiStream();
    }

    @Override
    public void stopAppStream() {
        client.stopAppAiStream();
    }

    @Override
    public int aiEnableState() {
        return client.aiSessionState().aiEnabled();
    }

    @Override
    public void refreshAiEnable() {
        client.refreshAiEnable();
    }

    @Override
    public void setAiEnable(boolean enabled) {
        client.setAiEnable(enabled);
    }

    @Override
    public void notifyNetworkState(boolean online) {
        client.sendPhoneNetworkState(online);
    }

    public void close() {
        audioConsumers.clear();
        imageConsumers.clear();
        sessionListeners.clear();
        client.setAiAudioStreamListener(null);
        client.setAiImageStreamListener(null);
        runtime.unwatchEvents(eventBridge);
    }

    private void onRecordEvent(@NonNull RecordControl.Event event) {
        SessionEvent mapped = null;
        if (event instanceof RecordControl.Event.AiSessionOpenRequested open) {
            mapped = new SessionEvent.OpenRequested(open.sessionId(), open.avType());
        } else if (event instanceof RecordControl.Event.AiSessionStopRequested stop) {
            mapped = new SessionEvent.StopRequested(stop.sessionId(), stop.reason());
        } else if (event instanceof RecordControl.Event.AiSessionStatusChanged status) {
            mapped = new SessionEvent.StatusChanged(status.status());
        } else if (event instanceof RecordControl.Event.AiEnableChanged enable) {
            mapped = new SessionEvent.AiEnableChanged(enable.enabled());
        } else if (event instanceof RecordControl.Event.AvStatusChanged av) {
            boolean active = av.status().status() == 1 || av.status().status() == 2;
            boolean hasVideo = active && av.status().avType() == 0;
            mapped = new SessionEvent.AvStreamChanged(active, hasVideo);
        } else if (event instanceof RecordControl.Event.AiSessionDisconnected) {
            mapped = new SessionEvent.Disconnected();
        }
        if (mapped == null) {
            return;
        }
        for (Consumer<SessionEvent> listener : sessionListeners) {
            listener.accept(mapped);
        }
    }
}
