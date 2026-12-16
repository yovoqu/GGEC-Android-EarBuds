package com.ggec.iot.domain.device.usecase;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.device.center.DeviceManagementCenter;
import com.ggec.iot.domain.device.model.DeviceId;

import java.util.Objects;

/**
 * 更新设备在 APP 台账中的本地展示别名。
 */
public final class RenameDevice {

    private final DeviceManagementCenter center;

    public RenameDevice(@NonNull DeviceManagementCenter center) {
        this.center = Objects.requireNonNull(center, "center");
    }

    public void execute(@NonNull DeviceId id, @NonNull String alias) {
        center.rename(id, alias);
    }
}
