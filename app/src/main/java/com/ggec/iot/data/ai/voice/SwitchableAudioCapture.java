package com.ggec.iot.data.ai.voice;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.model.AiAudioInputSource;
import com.ggec.iot.domain.ai.port.AiAudioCapture;

import java.util.Objects;

/**
 * 可热切换上行音频流输入源的采集器包装（用于私有协议设备模式）：
 * 在蓝牙设备私有协议流（{@link AiAudioInputSource#BLUETOOTH_DEVICE}）与
 * 手机内置麦克风（{@link AiAudioInputSource#PHONE_MIC}）之间平滑切换，
 * 上层 {@link AudioUplinkPipeline} 保持完全无感。
 */
public final class SwitchableAudioCapture implements AiAudioCapture {

    private final AiAudioCapture bluetoothCapture;
    private final AiAudioCapture phoneMicCapture;
    private final Object lock = new Object();

    private AiAudioInputSource activeSource = AiAudioInputSource.BLUETOOTH_DEVICE;
    @Nullable
    private Listener activeListener;

    public SwitchableAudioCapture(@NonNull AiAudioCapture bluetoothCapture,
                                  @NonNull AiAudioCapture phoneMicCapture) {
        this.bluetoothCapture = Objects.requireNonNull(bluetoothCapture, "bluetoothCapture");
        this.phoneMicCapture = Objects.requireNonNull(phoneMicCapture, "phoneMicCapture");
    }

    @Override
    public void start(@NonNull Listener listener) {
        Objects.requireNonNull(listener, "listener");
        AiAudioCapture target;
        synchronized (lock) {
            activeListener = listener;
            target = captureFor(activeSource);
        }
        target.start(listener);
    }

    /** 切换采集输入源；若当前正在采集，立即停止旧源并启动新源。 */
    public void switchTo(@NonNull AiAudioInputSource nextSource) {
        Objects.requireNonNull(nextSource, "nextSource");
        if (nextSource == AiAudioInputSource.MUTED) {
            return;
        }
        AiAudioCapture oldCapture = null;
        AiAudioCapture newCapture = null;
        Listener listener = null;
        synchronized (lock) {
            if (activeSource == nextSource) {
                return;
            }
            oldCapture = captureFor(activeSource);
            activeSource = nextSource;
            if (activeListener != null) {
                newCapture = captureFor(nextSource);
                listener = activeListener;
            }
        }
        if (listener != null && oldCapture != null && newCapture != null) {
            try {
                oldCapture.stop();
            } catch (RuntimeException ignored) {
            }
            newCapture.start(listener);
        }
    }

    @NonNull
    public AiAudioInputSource activeSource() {
        synchronized (lock) {
            return activeSource;
        }
    }

    @Override
    public void stop() {
        AiAudioCapture current;
        synchronized (lock) {
            if (activeListener == null) {
                return;
            }
            activeListener = null;
            current = captureFor(activeSource);
        }
        current.stop();
    }

    @NonNull
    private AiAudioCapture captureFor(@NonNull AiAudioInputSource source) {
        return source == AiAudioInputSource.PHONE_MIC ? phoneMicCapture : bluetoothCapture;
    }
}
