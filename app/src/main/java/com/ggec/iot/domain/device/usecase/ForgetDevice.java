package com.ggec.iot.domain.device.usecase;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.device.center.DeviceManagementCenter;
import com.ggec.iot.domain.device.model.DeviceId;

import java.util.Objects;

/**
 * 遗忘一台设备（若正在连接则先断开），从台账和信息中心注册表中彻底移除。
 */
public final class ForgetDevice {

    private final DeviceManagementCenter center;

    public ForgetDevice(@NonNull DeviceManagementCenter center) {
        this.center = Objects.requireNonNull(center, "center");
    }

    public void execute(@NonNull DeviceId id) {
        center.forget(id);
    }
}
