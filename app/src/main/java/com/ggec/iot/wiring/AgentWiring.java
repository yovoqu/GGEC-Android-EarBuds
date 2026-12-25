package com.ggec.iot.wiring;

import android.app.Application;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.agent.AgentControlPort;
import com.ggec.iot.domain.ai.agent.DeviceSignalBridgePort;
import com.ggec.iot.domain.ai.port.AiSettingsRepository;
import com.ggec.iot.domain.device.port.DeviceAiPort;
import com.ggec.iot.domain.device.port.Subscription;
import com.ggec.iot.provider.biz_agent.AgentPlatformProviders;
import com.ggec.iot.ui.ai.orb.AiSurfaceCoordinator;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 进程级多 Agent 数据源与系统网络装配桥（严格通过 ISP 窄端口对接）：
 * - 监听外设 {@link DeviceAiPort} 事件并投递给 {@link DeviceSignalBridgePort}
 * - 严格满足固件 3s 超时契约：OpenRequested 在 <50ms 内立即回 ACK/NCK
 * - 监听系统网络可达性并双向同步给 {@link AgentControlPort} 与已连接外设
 * - 安装纯 UI 表面协调器 {@link AiSurfaceCoordinator}
 */
public final class AgentWiring {

    private final Application application;
    private final AgentPlatformProviders agentProviders;
    private final DeviceSignalBridgePort deviceBridge;
    private final AgentControlPort controlPort;
    private final List<DeviceAiPort> devicePorts;
    private final AiSurfaceCoordinator surfaceCoordinator;
    private final List<Subscription> deviceSubscriptions = new ArrayList<>();

    @Nullable
    private ConnectivityManager connectivityManager;
    @Nullable
    private ConnectivityManager.NetworkCallback networkCallback;
    private volatile boolean online = true;
    private boolean started;

    public AgentWiring(
            @NonNull Application application,
            @NonNull AgentPlatformProviders agentProviders,
            @NonNull AiSettingsRepository settingsRepository,
            @NonNull List<DeviceAiPort> devicePorts) {
        this.application = Objects.requireNonNull(application, "application");
        this.agentProviders = Objects.requireNonNull(agentProviders, "agentProviders");
        this.deviceBridge = agentProviders.deviceBridge();
        this.controlPort = agentProviders.control();
        this.devicePorts = List.copyOf(Objects.requireNonNull(devicePorts, "devicePorts"));
        this.surfaceCoordinator = new AiSurfaceCoordinator(
                application, agentProviders.realtime(), settingsRepository);
    }

    public void start() {
        if (started) {
            return;
        }
        started = true;
        registerNetworkMonitor();
        for (DeviceAiPort port : devicePorts) {
            port.setManualOpenReply(true);
            deviceSubscriptions.add(port.observeSessionEvents(event -> handleDeviceEvent(port, event)));
            if (port.isConnected()) {
                port.notifyNetworkState(online);
                port.refreshAiEnable();
                if (port.isAvStreamActive()) {
                    deviceBridge.onDeviceAmbientStreamChanged(port, true, port.isAvVideoEnabled());
                }
            }
        }
        surfaceCoordinator.start();
    }

    public void release() {
        if (!started) {
            return;
        }
        started = false;
        surfaceCoordinator.release();
        unregisterNetworkMonitor();
        for (Subscription sub : deviceSubscriptions) {
            sub.unsubscribe();
        }
        deviceSubscriptions.clear();
        agentProviders.close();
    }

    private void handleDeviceEvent(@NonNull DeviceAiPort port, @NonNull DeviceAiPort.SessionEvent event) {
        if (event instanceof DeviceAiPort.SessionEvent.AvStreamChanged av) {
            deviceBridge.onDeviceAmbientStreamChanged(port, av.active(), av.hasVideo());
        } else if (event instanceof DeviceAiPort.SessionEvent.OpenRequested) {
            if (!online || !controlPort.isGlobalEnabled()) {
                port.rejectSessionOpen(DeviceAiPort.ERR_NOT_READY);
                return;
            }
            port.acceptSessionOpen();
            deviceBridge.onDeviceDirectTurnStarted(port);
        } else if (event instanceof DeviceAiPort.SessionEvent.StopRequested) {
            deviceBridge.onDeviceDirectTurnEnded(port);
        } else if (event instanceof DeviceAiPort.SessionEvent.AiEnableChanged enable) {
            deviceBridge.syncGlobalEnabledFromDevice(enable.enabled());
        } else if (event instanceof DeviceAiPort.SessionEvent.Disconnected) {
            deviceBridge.onDeviceDisconnected(port);
        }
    }

    private void registerNetworkMonitor() {
        connectivityManager = (ConnectivityManager) application.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (connectivityManager == null) {
            return;
        }
        online = queryOnline(connectivityManager);
        controlPort.setNetworkAvailable(online);
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(@NonNull Network network) {
                updateOnline(true);
            }

            @Override
            public void onLost(@NonNull Network network) {
                updateOnline(queryOnline(connectivityManager));
            }
        };
        try {
            connectivityManager.registerDefaultNetworkCallback(networkCallback);
        } catch (RuntimeException ignored) {
        }
    }

    private void unregisterNetworkMonitor() {
        if (connectivityManager != null && networkCallback != null) {
            try {
                connectivityManager.unregisterNetworkCallback(networkCallback);
            } catch (RuntimeException ignored) {
            }
        }
        networkCallback = null;
        connectivityManager = null;
    }

    private void updateOnline(boolean next) {
        online = next;
        controlPort.setNetworkAvailable(next);
        for (DeviceAiPort port : devicePorts) {
            if (port.isConnected()) {
                port.notifyNetworkState(next);
            }
        }
    }

    private static boolean queryOnline(@Nullable ConnectivityManager cm) {
        if (cm == null) {
            return true;
        }
        Network active = cm.getActiveNetwork();
        if (active == null) {
            return false;
        }
        NetworkCapabilities caps = cm.getNetworkCapabilities(active);
        return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
    }
}
