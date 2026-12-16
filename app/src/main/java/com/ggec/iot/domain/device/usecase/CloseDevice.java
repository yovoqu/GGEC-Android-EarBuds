package com.ggec.iot.domain.device.usecase;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.device.center.DeviceManagementCenter;

import java.util.Objects;

/**
 * 主动断开当前活跃设备，清空其设备信息管理中心的实时态并保留静态台账记录。
 */
public final class CloseDevice {

    private final DeviceManagementCenter center;

    public CloseDevice(@NonNull DeviceManagementCenter center) {
        this.center = Objects.requireNonNull(center, "center");
    }

    public void execute() {
        center.closeActive();
    }
}
