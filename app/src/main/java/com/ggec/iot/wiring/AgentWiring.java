package com.ggec.iot.wiring;

import android.app.Application;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Handler;
import android.os.Looper;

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
 * <ul>
 *   <li>监听外设 {@link DeviceAiPort} 事件并投递给 {@link DeviceSignalBridgePort}；</li>
 *   <li>严格满足固件 3s 超时契约：OpenRequested 在 &lt;50ms 内立即回 ACK/NCK；</li>
 *   <li>监听系统网络可达性并始终同步至 {@link DeviceAiPort#notifyNetworkState(boolean)}（无论当前是否已连接，确保建连绑定后第一时间下发 §3.8.4 CmdNetwork），
 *       并对 Wi-Fi/蜂窝切换时的瞬时断网做 1.5s 防抖，避免误报 0 再报 1；</li>
 *   <li>安装纯 UI 表面协调器 {@link AiSurfaceCoordinator}。</li>
 * </ul>
 */
public final class AgentWiring {

    /** Wi-Fi <-> 蜂窝切换等瞬时断网防抖窗口，防止误发 CmdNetwork(0) 中断设备 AI 会话。 */
    private static final long OFFLINE_DEBOUNCE_MS = 1_500L;

    private final Application application;
    private final AgentPlatformProviders agentProviders;
    private final DeviceSignalBridgePort deviceBridge;
    private final AgentControlPort controlPort;
    private final List<DeviceAiPort> devicePorts;
    private final AiSurfaceCoordinator surfaceCoordinator;
    private final List<Subscription> deviceSubscriptions = new ArrayList<>();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());

    @Nullable
    private ConnectivityManager connectivityManager;
    @Nullable
    private ConnectivityManager.NetworkCallback networkCallback;
    private volatile boolean online = true;
    private boolean started;

    private final Runnable confirmOfflineTask = () -> {
        boolean stillOnline = queryOnline(connectivityManager);
        applyOnlineState(stillOnline, false);
    };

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
            // 无论当前是否已连接，都先同步初始网络状态，确保后续 BLE 建连完成 CmdBond 后必发 §3.8.4 CmdNetwork。
            port.notifyNetworkState(online);
            if (port.isConnected()) {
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
        mainHandler.removeCallbacks(confirmOfflineTask);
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
                scheduleNetworkReevaluation(connectivityManager, network, null);
            }

            @Override
            public void onCapabilitiesChanged(@NonNull Network network, @NonNull NetworkCapabilities caps) {
                scheduleNetworkReevaluation(connectivityManager, network, caps);
            }

            @Override
            public void onLost(@NonNull Network network) {
                mainHandler.post(() -> {
                    if (queryOnline(connectivityManager)) {
                        applyOnlineState(true, false);
                    } else {
                        mainHandler.removeCallbacks(confirmOfflineTask);
                        mainHandler.postDelayed(confirmOfflineTask, OFFLINE_DEBOUNCE_MS);
                    }
                });
            }
        };
        try {
            connectivityManager.registerDefaultNetworkCallback(networkCallback);
        } catch (RuntimeException ignored) {
        }
    }

    private void scheduleNetworkReevaluation(
            @Nullable ConnectivityManager cm,
            @NonNull Network network,
            @Nullable NetworkCapabilities explicitCaps) {
        mainHandler.post(() -> {
            NetworkCapabilities caps = explicitCaps != null
                    ? explicitCaps
                    : (cm != null ? cm.getNetworkCapabilities(network) : null);
            boolean hasInternet = hasUsableInternet(caps) || queryOnline(cm);
            if (hasInternet) {
                mainHandler.removeCallbacks(confirmOfflineTask);
                applyOnlineState(true, false);
            } else {
                mainHandler.removeCallbacks(confirmOfflineTask);
                mainHandler.postDelayed(confirmOfflineTask, OFFLINE_DEBOUNCE_MS);
            }
        });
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

    private void applyOnlineState(boolean next, boolean forceNotify) {
        boolean changed = (online != next);
        online = next;
        if (!changed && !forceNotify) {
            return;
        }
        controlPort.setNetworkAvailable(next);
        for (DeviceAiPort port : devicePorts) {
            // 始终更新外设端口缓存，已绑定连接会实时下发 IND，未连接时缓存在建连后第一时间下发。
            port.notifyNetworkState(next);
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
        return hasUsableInternet(cm.getNetworkCapabilities(active));
    }

    private static boolean hasUsableInternet(@Nullable NetworkCapabilities caps) {
        if (caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) {
            return false;
        }
        // 排除仅剩 VPN 虚拟网卡但底层 Wi-Fi/蜂窝/以太网全断的假在线状态（如 v2rayNG/Clash 开启时关闭 Wi-Fi 与流量）。
        // VPN 底层有实际物理网络时，Android 会将底层传输合并到 Transports（如 WIFI|VPN、CELLULAR|VPN）。
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                || caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
                || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET);
    }
}
