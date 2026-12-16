package com.ggec.iot.domain.device.usecase;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.device.center.DeviceManagementCenter;
import com.ggec.iot.domain.device.model.ConnectSettlement;
import com.ggec.iot.domain.device.model.DeviceTarget;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * 打开并连接一台设备（自动切走旧设备、纳入台账并触发首次设备信息拉取策略）。
 */
public final class OpenDevice {

    private final DeviceManagementCenter center;

    public OpenDevice(@NonNull DeviceManagementCenter center) {
        this.center = Objects.requireNonNull(center, "center");
    }

    public void execute(@NonNull DeviceTarget target,
                        @NonNull Consumer<ConnectSettlement> onSettled) {
        center.open(target, onSettled);
    }
}
