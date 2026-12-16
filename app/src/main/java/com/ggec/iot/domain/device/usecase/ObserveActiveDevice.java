package com.ggec.iot.domain.device.usecase;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.device.center.DeviceManagementCenter;
import com.ggec.iot.domain.device.model.DeviceInfoSnapshot;
import com.ggec.iot.domain.device.port.Subscription;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * 观察当前活跃设备的完整信息快照（{@link Optional#empty()} 表示无活跃设备，例如最后一台设备被遗忘）。
 */
public final class ObserveActiveDevice {

    private final DeviceManagementCenter center;

    public ObserveActiveDevice(@NonNull DeviceManagementCenter center) {
        this.center = Objects.requireNonNull(center, "center");
    }

    @NonNull
    public Optional<DeviceInfoSnapshot> current() {
        return center.currentActive();
    }

    @NonNull
    public Subscription execute(@NonNull Consumer<Optional<DeviceInfoSnapshot>> listener) {
        return center.observeActive(listener);
    }
}
