package com.ggec.iot.domain.device.usecase;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.device.center.DeviceManagementCenter;
import com.ggec.iot.domain.device.model.DeviceAction;
import com.ggec.iot.domain.device.model.DeviceWriteResult;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * 对当前活跃设备执行类型化动作（找耳机、重命名、双连接操作、重启/重置等）。
 */
public final class RunDeviceAction {

    private final DeviceManagementCenter center;

    public RunDeviceAction(@NonNull DeviceManagementCenter center) {
        this.center = Objects.requireNonNull(center, "center");
    }

    public void execute(@NonNull DeviceAction action,
                        @NonNull Consumer<DeviceWriteResult> callback) {
        center.performAction(action, callback);
    }
}
