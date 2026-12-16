package com.ggec.iot.domain.device.model;

import androidx.annotation.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * 设备台账实时视图：包含每台设备对应 {@code DeviceInfoCenter} 的最新 {@link DeviceInfoSnapshot}
 * 以及当前活跃设备 ID。UI 只需订阅这一个流即可拿到完整台账与活跃设备实时状态。
 */
public record DeviceRosterView(
        List<DeviceInfoSnapshot> devices,
        @Nullable DeviceId activeId) {

    public DeviceRosterView {
        devices = List.copyOf(Objects.requireNonNull(devices, "devices"));
    }

    public static DeviceRosterView empty() {
        return new DeviceRosterView(List.of(), null);
    }

    public boolean isEmpty() {
        return devices.isEmpty();
    }

    public Optional<DeviceInfoSnapshot> find(DeviceId id) {
        if (id == null) {
            return Optional.empty();
        }
        for (DeviceInfoSnapshot device : devices) {
            if (device.id().equals(id)) {
                return Optional.of(device);
            }
        }
        return Optional.empty();
    }

    public Optional<DeviceInfoSnapshot> active() {
        return find(activeId);
    }
}
