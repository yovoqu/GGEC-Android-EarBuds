package com.ggec.iot.data.ai.voice;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.port.AiAudioCapture;
import com.ggec.iot.domain.device.port.DeviceAiPort;
import com.ggec.iot.domain.device.port.Subscription;

import java.util.Objects;

/**
 * 设备私有协议音频流采集器（实现 {@link AiAudioCapture}）。
 *
 * <p>App 侧只消费 {@link DeviceAiPort#subscribeAudioStream} 给出的 PCM16 单声道实时流，
 * 并监听 {@link DeviceAiPort.SessionEvent.Disconnected} 以在设备断连时主动报错，
 * 不感知底层 BLE、Opus 解码或设备私有协议帧结构。</p>
 */
public final class DeviceStreamAudioCapture implements AiAudioCapture {

    private final DeviceAiPort deviceAiPort;
    private final Object lock = new Object();
    @Nullable
    private Subscription audioSubscription;
    @Nullable
    private Subscription sessionSubscription;

    public DeviceStreamAudioCapture(@NonNull DeviceAiPort deviceAiPort) {
        this.deviceAiPort = Objects.requireNonNull(deviceAiPort, "deviceAiPort");
    }

    @Override
    public void start(@NonNull Listener listener) {
        Objects.requireNonNull(listener, "listener");
        stop();
        if (!deviceAiPort.isConnected()) {
            listener.onFailure(AiFailureKind.NETWORK, "Device is not connected");
            return;
        }
        Subscription audioSub = deviceAiPort.subscribeAudioStream(listener::onPcm);
        Subscription sessionSub = deviceAiPort.observeSessionEvents(event -> {
            if (event instanceof DeviceAiPort.SessionEvent.Disconnected) {
                listener.onFailure(AiFailureKind.NETWORK, "Device disconnected");
            }
        });
        synchronized (lock) {
            audioSubscription = audioSub;
            sessionSubscription = sessionSub;
        }
    }

    @Override
    public void stop() {
        Subscription currentAudio;
        Subscription currentSession;
        synchronized (lock) {
            currentAudio = audioSubscription;
            currentSession = sessionSubscription;
            audioSubscription = null;
            sessionSubscription = null;
        }
        if (currentAudio != null) {
            currentAudio.unsubscribe();
        }
        if (currentSession != null) {
            currentSession.unsubscribe();
        }
    }
}
