package com.ggec.iot.ui.device.home;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.device.model.DeviceFailure;

import java.util.Objects;

/**
 * 设备首页一次性事件（由 {@link DeviceHomeViewModel} 上抛，宿主消费后不重放）。
 */
public sealed interface DeviceHomeEvent {

    record OpenSucceeded() implements DeviceHomeEvent {
    }

    record OpenFailed(@NonNull DeviceFailure failure) implements DeviceHomeEvent {
        public OpenFailed {
            Objects.requireNonNull(failure, "failure");
        }
    }

    record StoreFailed() implements DeviceHomeEvent {
    }

    record DeviceMissing() implements DeviceHomeEvent {
    }

    record WriteFailed(@NonNull DeviceFailure failure) implements DeviceHomeEvent {
        public WriteFailed {
            Objects.requireNonNull(failure, "failure");
        }
    }
}
