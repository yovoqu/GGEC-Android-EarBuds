package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.device.port.DeviceAiPort;

/**
 * 外设数据源信号桥接专用端口（仅 wiring/AgentWiring 持有，ViewModel 完全不可见）。
 */
public interface DeviceSignalBridgePort {

    void onDeviceAmbientStreamChanged(@NonNull DeviceAiPort port, boolean active, boolean hasVideo);

    void onDeviceDirectTurnStarted(@NonNull DeviceAiPort port);

    void onDeviceDirectTurnEnded(@NonNull DeviceAiPort port);

    void onDeviceDisconnected(@NonNull DeviceAiPort port);

    void syncGlobalEnabledFromDevice(boolean enabled);
}
