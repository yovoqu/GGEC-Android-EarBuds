package com.ggec.iot.domain.device.usecase;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.device.center.DeviceManagementCenter;
import com.ggec.iot.domain.device.model.ControlValue;
import com.ggec.iot.domain.device.model.DeviceWriteResult;

import java.util.Objects;
import java.util.function.Consumer;

/**
 * 写入当前活跃设备的控制项。
 */
public final class WriteDeviceControl {

    private final DeviceManagementCenter center;

    public WriteDeviceControl(@NonNull DeviceManagementCenter center) {
        this.center = Objects.requireNonNull(center, "center");
    }

    public void execute(@NonNull String capabilityId,
                        @NonNull ControlValue value,
                        @NonNull Consumer<DeviceWriteResult> callback) {
        execute(capabilityId, value, () -> { }, callback);
    }

    public void execute(@NonNull String capabilityId,
                        @NonNull ControlValue value,
                        @NonNull Runnable onStarted,
                        @NonNull Consumer<DeviceWriteResult> callback) {
        center.writeControl(capabilityId, value, onStarted, callback);
    }
}
