package com.ggec.iot.wiring.device;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.data.ai.voice.BluetoothStreamAudioSource;
import com.ggec.iot.domain.ai.port.AiAudioSourceCatalog;
import com.ggec.iot.domain.device.model.DeviceInfoSnapshot;
import com.ggec.iot.domain.device.model.RecordMode;
import com.ggec.iot.domain.device.port.DeviceCapabilityCatalog;
import com.ggec.iot.domain.device.port.RecordPort;
import com.ggec.iot.domain.device.port.Subscription;
import com.ggec.iot.domain.device.usecase.ObserveActiveDevice;

import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 活跃设备管理中心 → AI 音频输入源目录的桥接器（不再反向引用 ui 层常量）。
 */
public final class DeviceBluetoothAudioSourceBridge {

    private static final String CAP_ACTIVE_DUPLEX = "ACTIVE_DUPLEX";

    private final ObserveActiveDevice observeActive;
    private final RecordPort recordPort;
    private final AiAudioSourceCatalog audioSourceCatalog;
    @Nullable
    private final DeviceCapabilityCatalog capabilityCatalog;
    private final Object lock = new Object();

    private final AtomicReference<Subscription> subscription = new AtomicReference<>();
    @Nullable
    private String registeredKey;

    public DeviceBluetoothAudioSourceBridge(@NonNull ObserveActiveDevice observeActive,
                                            @NonNull RecordPort recordPort,
                                            @NonNull AiAudioSourceCatalog audioSourceCatalog,
                                            @Nullable DeviceCapabilityCatalog capabilityCatalog) {
        this.observeActive = Objects.requireNonNull(observeActive, "observeActive");
        this.recordPort = Objects.requireNonNull(recordPort, "recordPort");
        this.audioSourceCatalog = Objects.requireNonNull(audioSourceCatalog, "audioSourceCatalog");
        this.capabilityCatalog = capabilityCatalog;
    }

    public void start() {
        if (subscription.get() != null) {
            return;
        }
        // 在锁外订阅，杜绝与 DeviceManagementCenter.lock 的 AB-BA 死锁。
        Subscription sub = observeActive.execute(this::onSnapshot);
        if (!subscription.compareAndSet(null, sub)) {
            sub.unsubscribe();
        }
    }

    public void stop() {
        Subscription active = subscription.getAndSet(null);
        synchronized (lock) {
            registeredKey = null;
        }
        if (active != null) {
            active.unsubscribe();
        }
        audioSourceCatalog.unregisterExternal(BluetoothStreamAudioSource.SOURCE_ID);
    }

    private void onSnapshot(@NonNull Optional<DeviceInfoSnapshot> maybeSnapshot) {
        DeviceInfoSnapshot snapshot = maybeSnapshot.orElse(null);
        boolean ready = snapshot != null && snapshot.isLive()
                && recordPort.supportedModes().contains(RecordMode.STREAM);
        if (!ready) {
            boolean wasRegistered;
            synchronized (lock) {
                wasRegistered = registeredKey != null;
                registeredKey = null;
            }
            if (wasRegistered) {
                audioSourceCatalog.unregisterExternal(BluetoothStreamAudioSource.SOURCE_ID);
            }
            return;
        }
        String label = snapshot.displayName();
        boolean activeDuplex = capabilityCatalog != null
                && capabilityCatalog.model(snapshot.id().modelId())
                        .map(p -> p.supports(CAP_ACTIVE_DUPLEX))
                        .orElse(false);
        String key = label + "|" + activeDuplex;
        synchronized (lock) {
            if (key.equals(registeredKey)) {
                return;
            }
            registeredKey = key;
        }
        audioSourceCatalog.registerExternal(
                new BluetoothStreamAudioSource(recordPort, label, activeDuplex));
    }
}
