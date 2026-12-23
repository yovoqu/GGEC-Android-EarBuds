package com.ggec.iot.data.ai.voice;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.port.AiAudioCapture;
import com.ggec.iot.domain.device.port.DeviceAiPort;
import com.ggec.iot.domain.device.port.Subscription;

import java.util.Objects;

/**
 * 设备私有协议音频流采集器（实现 {@link AiAudioCapture}）。
 *
 * <p>App 侧只消费 {@link DeviceAiPort#subscribeAudioStream} 给出的 PCM16 单声道实时流，
 * 不感知底层 BLE、Opus 解码或设备私有协议帧结构。</p>
 */
public final class DeviceStreamAudioCapture implements AiAudioCapture {

    private final DeviceAiPort deviceAiPort;
    private final Object lock = new Object();
    @Nullable
    private Subscription subscription;

    public DeviceStreamAudioCapture(@NonNull DeviceAiPort deviceAiPort) {
        this.deviceAiPort = Objects.requireNonNull(deviceAiPort, "deviceAiPort");
    }

    @Override
    public void start(@NonNull Listener listener) {
        Objects.requireNonNull(listener, "listener");
        stop();
        Subscription sub = deviceAiPort.subscribeAudioStream(listener::onPcm);
        synchronized (lock) {
            subscription = sub;
        }
    }

    @Override
    public void stop() {
        Subscription current;
        synchronized (lock) {
            current = subscription;
            subscription = null;
        }
        if (current != null) {
            current.unsubscribe();
        }
    }
}
