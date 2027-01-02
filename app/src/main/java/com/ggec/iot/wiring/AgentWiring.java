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
import com.ggec.iot.domain.ai.port.ProactiveNotificationPort;
import com.ggec.iot.domain.ai.usecase.ObserveAiSettings;
import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.ggec.iot.domain.device.port.Subscription;
import com.ggec.iot.domain.diagnostics.AppFault;
import com.ggec.iot.domain.diagnostics.AppLog;
import com.ggec.iot.provider.biz_agent.AgentPlatformProviders;
import com.ggec.iot.ui.ai.orb.AiSurfaceCoordinator;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * 进程级多 Agent 通用终端事件与系统网络装配桥（严格设备无关，零私有硬件协议耦合）：
 * <ul>
 *   <li>监听所有已注册 {@link AgentEndpointPort}（含多模态穿戴与 AIClip HS02/WY01）并统一转发至 {@link DeviceSignalBridgePort}；</li>
 *   <li>监听系统网络可达性（带 1.5s Wi-Fi/蜂窝切换防抖）并同步至平台与各终端适配器；</li>
 *   <li>安装纯 UI 表面协调器 {@link AiSurfaceCoordinator}。</li>
 * </ul>
 */
public final class AgentWiring {

    /** Wi-Fi <-> 蜂窝切换等瞬时断网防抖窗口。 */
    private static final long OFFLINE_DEBOUNCE_MS = 1_500L;

    private final Application application;
    private final AgentPlatformProviders agentProviders;
    private final DeviceSignalBridgePort deviceBridge;
    private final AgentControlPort controlPort;
    private final List<AgentEndpointPort> endpoints;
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
            @NonNull List<AgentEndpointPort> endpoints,
            @NonNull ProactiveNotificationPort proactiveNotificationPort) {
        this.application = Objects.requireNonNull(application, "application");
        this.agentProviders = Objects.requireNonNull(agentProviders, "agentProviders");
        this.deviceBridge = agentProviders.deviceBridge();
        this.controlPort = agentProviders.control();
        this.endpoints = List.copyOf(Objects.requireNonNull(endpoints, "endpoints"));
        this.surfaceCoordinator = new AiSurfaceCoordinator(
                application,
                agentProviders.realtime(),
                agentProviders.control(),
                new ObserveAiSettings(settingsRepository),
                proactiveNotificationPort);
    }

    public void start() {
        if (started) {
            return;
        }
        started = true;
        registerNetworkMonitor();
        for (AgentEndpointPort endpoint : endpoints) {
            deviceSubscriptions.add(endpoint.observeEvents(event -> {
                if (event instanceof AgentEndpointPort.EndpointEvent.Connected) {
                    AppLog.i("AgentWiring", "Endpoint connected: " + endpoint.endpointId()
                            + ", syncing online=" + online + " and refreshing endpoint aiEnable");
                    endpoint.syncHostNetworkState(online);
                    endpoint.refreshEndpointAiEnable();
                }
                deviceBridge.onEndpointEvent(endpoint, event);
            }));
            endpoint.syncHostNetworkState(online);
            if (endpoint.isConnected()) {
                deviceBridge.onEndpointEvent(endpoint, new AgentEndpointPort.EndpointEvent.Connected());
                endpoint.refreshEndpointAiEnable();
                if (endpoint.supportsContinuousAmbientStream() && endpoint.isAmbientStreamActive()) {
                    deviceBridge.onEndpointEvent(endpoint,
                            new AgentEndpointPort.EndpointEvent.AmbientStreamChanged(
                                    true, endpoint.isVisualStreamActive()));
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
        } catch (RuntimeException ex) {
            AppLog.w("AgentWiring", "registerDefaultNetworkCallback failed", ex);
            AppFault.report(AppFault.Domain.NETWORK, "NETWORK_CALLBACK_REGISTER_FAILED",
                    "AgentWiring", "registerDefaultNetworkCallback failed: " + ex.getMessage(), true, ex);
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
            } catch (RuntimeException ex) {
                AppLog.w("AgentWiring", "unregisterNetworkCallback failed", ex);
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
        AppLog.stateTransition("AgentWiring", "HostNetwork",
                (!next) ? "ONLINE" : "OFFLINE", next ? "ONLINE" : "OFFLINE",
                forceNotify ? "force_sync" : "connectivity_change");
        controlPort.setNetworkAvailable(next);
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
