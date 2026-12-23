package com.ggec.iot.ui.device.find;

import androidx.annotation.NonNull;

/** 查找设备页界面状态：设备名 + 显式 {@link FindDevicePhase}。 */
public record FindDeviceUiState(@NonNull String name,
                                @NonNull FindDevicePhase phase) {

    public FindDeviceUiState {
        name = name == null ? "" : name;
        phase = phase == null ? new FindDevicePhase.Disconnected() : phase;
    }

    public boolean interactive() {
        return phase.isInteractive();
    }

    @NonNull
    public static FindDeviceUiState idle() {
        return new FindDeviceUiState("", new FindDevicePhase.Disconnected());
    }
}
