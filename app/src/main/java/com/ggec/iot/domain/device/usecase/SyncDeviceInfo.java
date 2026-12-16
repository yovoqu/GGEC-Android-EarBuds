package com.ggec.iot.domain.device.usecase;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.device.center.DeviceManagementCenter;
import com.ggec.iot.domain.device.model.RefreshScope;

import java.util.Objects;

/**
 * 显式触发当前活跃设备按指定作用域刷新设备信息（由其 {@code DeviceSyncStrategy} 编排执行）。
 */
public final class SyncDeviceInfo {

    private final DeviceManagementCenter center;

    public SyncDeviceInfo(@NonNull DeviceManagementCenter center) {
        this.center = Objects.requireNonNull(center, "center");
    }

    public void execute(@NonNull RefreshScope scope) {
        center.refreshActive(scope);
    }

    public void executeAll() {
        center.refreshActive(RefreshScope.ALL);
    }
}
