package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.device.port.AgentEndpointPort;

/**
 * 终端事件信号桥接专用端口（设备无关，仅 wiring/AgentWiring 持有，ViewModel 完全不可见）。
 */
public interface DeviceSignalBridgePort {

    void onEndpointEvent(
            @NonNull AgentEndpointPort endpoint,
            @NonNull AgentEndpointPort.EndpointEvent event);
}
