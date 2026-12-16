package com.ggec.iot.domain.device.usecase;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.device.center.DeviceInfoCenter;
import com.ggec.iot.domain.device.center.DeviceManagementCenter;
import com.ggec.iot.domain.device.model.DeviceId;
import com.ggec.iot.domain.device.model.DeviceInfoSnapshot;
import com.ggec.iot.domain.device.port.Subscription;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * 观察指定某一台设备的 {@link DeviceInfoCenter}。
 */
public final class ObserveDeviceInfo {

    private final DeviceManagementCenter center;

    public ObserveDeviceInfo(@NonNull DeviceManagementCenter center) {
        this.center = Objects.requireNonNull(center, "center");
    }

    @Nullable
    public DeviceInfoSnapshot current(@NonNull DeviceId id) {
        return center.centerOf(id).map(DeviceInfoCenter::current).orElse(null);
    }

    @NonNull
    public Subscription execute(@NonNull DeviceId id,
                                @NonNull Consumer<DeviceInfoSnapshot> listener) {
        return center.observeDevice(id, listener);
    }
}
