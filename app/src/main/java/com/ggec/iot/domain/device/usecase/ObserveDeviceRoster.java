package com.ggec.iot.domain.device.usecase;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.device.center.DeviceManagementCenter;
import com.ggec.iot.domain.device.model.DeviceRosterView;
import com.ggec.iot.domain.device.port.Subscription;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * 观察完整设备台账视图（每台设备均携带其独立 {@code DeviceInfoCenter} 的最新快照）。
 */
public final class ObserveDeviceRoster {

    private final DeviceManagementCenter center;

    public ObserveDeviceRoster(@NonNull DeviceManagementCenter center) {
        this.center = Objects.requireNonNull(center, "center");
    }

    @NonNull
    public DeviceRosterView current() {
        return center.currentRoster();
    }

    @NonNull
    public Subscription execute(@NonNull Consumer<DeviceRosterView> listener) {
        return center.observeRoster(listener);
    }
}
