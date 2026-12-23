package com.ggec.iot.platform.ai;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.model.AiAudioTransportMode;
import com.ggec.iot.domain.ai.model.AiToolResult;
import com.ggec.iot.domain.ai.model.AiToolSpec;
import com.ggec.iot.domain.ai.port.AiToolRuntime;
import com.ggec.iot.domain.device.port.DeviceAiPort;
import com.ggec.iot.domain.device.port.Subscription;
import com.ggec.iot.ui.ai.call.AiCallActivity;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * 全局设备 AI 会话协调器：
 * <ul>
 *   <li>显式会话状态机（{@code IDLE -> OPENING -> ACTIVE -> IDLE}）与触发设备绑定，
 *       杜绝重复 OpenRequested 竞态与多设备串扰；</li>
 *   <li>在回复设备 ACK 之前校验网络与前台状态：不可拉起时直接 NCK（ERR_NOT_READY），
 *       绝不让设备在后台空推音频流；</li>
 *   <li>监听系统网络变化并向所有支持 AI 会话的设备同步联网状态（CmdNetwork）。</li>
 * </ul>
 */
public final class DeviceAiSessionCoordinator {

    public enum SessionPhase {
        IDLE, OPENING, ACTIVE
    }

    public interface CallTerminationListener {
        void onDeviceEndedSession();
    }

    private final Application application;
    private final List<DeviceAiPort> aiPorts;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<Subscription> eventSubscriptions = new ArrayList<>();
    private final CopyOnWriteArrayList<CallTerminationListener> terminationListeners =
            new CopyOnWriteArrayList<>();

    private final Object stateLock = new Object();
    private SessionPhase phase = SessionPhase.IDLE;
    @Nullable
    private DeviceAiPort sessionBoundPort;

    @Nullable
    private ConnectivityManager connectivityManager;
    @Nullable
    private ConnectivityManager.NetworkCallback networkCallback;
    private volatile boolean phoneOnline = true;
    private volatile int startedActivityCount;
    @Nullable
    private volatile Activity topActivity;
    private boolean started;

    private final Application.ActivityLifecycleCallbacks lifecycleCallbacks =
            new Application.ActivityLifecycleCallbacks() {
                @Override
                public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle savedInstanceState) {
                }

                @Override
                public void onActivityStarted(@NonNull Activity activity) {
                    startedActivityCount++;
                    topActivity = activity;
                }

                @Override
                public void onActivityResumed(@NonNull Activity activity) {
                    topActivity = activity;
                }

                @Override
                public void onActivityPaused(@NonNull Activity activity) {
                }

                @Override
                public void onActivityStopped(@NonNull Activity activity) {
                    startedActivityCount = Math.max(0, startedActivityCount - 1);
                    if (topActivity == activity && startedActivityCount == 0) {
                        topActivity = null;
                    }
                }

                @Override
                public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle outState) {
                }

                @Override
                public void onActivityDestroyed(@NonNull Activity activity) {
                    if (topActivity == activity) {
                        topActivity = null;
                    }
                }
            };

    private final AiToolRuntime toolRuntime = new AiToolRuntime() {
        @NonNull
        @Override
        public List<AiToolSpec> tools() {
            DeviceAiPort active = activeSessionPort();
            return active != null ? active.tools() : List.of();
        }

        @Override
        public void execute(@NonNull String name,
                            @NonNull String argumentsJson,
                            @NonNull Consumer<AiToolResult> callback) {
            DeviceAiPort active = activeSessionPort();
            if (active == null) {
                callback.accept(AiToolResult.error("No AI-capable device connected"));
                return;
            }
            active.executeTool(name, argumentsJson, callback);
        }
    };

    public DeviceAiSessionCoordinator(@NonNull Application application,
                                      @NonNull List<DeviceAiPort> aiPorts) {
        this.application = Objects.requireNonNull(application, "application");
        this.aiPorts = List.copyOf(Objects.requireNonNull(aiPorts, "aiPorts"));
    }

    public void start() {
        if (started) {
            return;
        }
        started = true;
        application.registerActivityLifecycleCallbacks(lifecycleCallbacks);
        startNetworkMonitor();
        for (DeviceAiPort port : aiPorts) {
            port.setManualOpenReply(true);
            port.notifyNetworkState(phoneOnline);
            eventSubscriptions.add(port.observeSessionEvents(event -> onDeviceSessionEvent(port, event)));
        }
    }

    public void release() {
        if (!started) {
            return;
        }
        started = false;
        application.unregisterActivityLifecycleCallbacks(lifecycleCallbacks);
        stopNetworkMonitor();
        for (Subscription sub : eventSubscriptions) {
            sub.unsubscribe();
        }
        eventSubscriptions.clear();
        terminationListeners.clear();
        topActivity = null;
        startedActivityCount = 0;
        synchronized (stateLock) {
            phase = SessionPhase.IDLE;
            sessionBoundPort = null;
        }
    }

    @NonNull
    public SessionPhase sessionPhase() {
        synchronized (stateLock) {
            return phase;
        }
    }

    /** 当前通话绑定的设备端口；若未显式绑定，回退到首个已连接的 AI 设备端口。 */
    @Nullable
    public DeviceAiPort activeSessionPort() {
        synchronized (stateLock) {
            if (sessionBoundPort != null) {
                return sessionBoundPort;
            }
        }
        return activeConnectedPort();
    }

    /** 当前已连接且具备 AI 扩展能力的设备端口；无则 null。 */
    @Nullable
    public DeviceAiPort activeConnectedPort() {
        for (DeviceAiPort port : aiPorts) {
            if (port.isConnected()) {
                return port;
            }
        }
        return null;
    }

    /** 当前通话应使用的上行音频传输模式。 */
    @NonNull
    public AiAudioTransportMode currentAudioTransportMode() {
        DeviceAiPort active = activeSessionPort();
        return active != null ? active.audioTransportMode() : AiAudioTransportMode.SYSTEM_COMMUNICATION;
    }

    /** 当前活跃设备暴露的 Function Calling 工具运行时。 */
    @NonNull
    public AiToolRuntime activeToolRuntime() {
        return toolRuntime;
    }

    public void registerTerminationListener(@NonNull CallTerminationListener listener) {
        terminationListeners.addIfAbsent(Objects.requireNonNull(listener, "listener"));
    }

    public void unregisterTerminationListener(@NonNull CallTerminationListener listener) {
        terminationListeners.remove(listener);
    }

    /**
     * 标记通话正式开始。
     *
     * @return true 表示本次通话已绑定到一个具备 AI 扩展能力的设备端口
     */
    public boolean onCallStarted() {
        synchronized (stateLock) {
            if (sessionBoundPort == null) {
                sessionBoundPort = activeConnectedPort();
            }
            phase = SessionPhase.ACTIVE;
            return sessionBoundPort != null;
        }
    }

    /**
     * 通话结束时调用。
     *
     * @param notifyDevice true 表示由 App 主动挂断，需要向绑定设备发送 CmdAiSessionEnd
     */
    public void onCallEnded(boolean notifyDevice) {
        DeviceAiPort bound;
        boolean shouldNotify;
        synchronized (stateLock) {
            bound = sessionBoundPort;
            shouldNotify = notifyDevice && bound != null && phase != SessionPhase.IDLE;
            phase = SessionPhase.IDLE;
            sessionBoundPort = null;
        }
        if (shouldNotify && bound.isConnected()) {
            bound.endSession();
        }
    }

    private void onDeviceSessionEvent(@NonNull DeviceAiPort port,
                                      @NonNull DeviceAiPort.SessionEvent event) {
        if (event instanceof DeviceAiPort.SessionEvent.OpenRequested) {
            handleOpenRequested(port);
            return;
        }
        if (event instanceof DeviceAiPort.SessionEvent.StopRequested
                || event instanceof DeviceAiPort.SessionEvent.Disconnected
                || (event instanceof DeviceAiPort.SessionEvent.StatusChanged status && status.status() == 0)) {
            boolean shouldTerminate;
            synchronized (stateLock) {
                if (phase == SessionPhase.IDLE || sessionBoundPort != port) {
                    return;
                }
                phase = SessionPhase.IDLE;
                sessionBoundPort = null;
                shouldTerminate = true;
            }
            if (shouldTerminate) {
                mainHandler.post(() -> {
                    for (CallTerminationListener listener : terminationListeners) {
                        listener.onDeviceEndedSession();
                    }
                });
            }
        }
    }

    private void handleOpenRequested(@NonNull DeviceAiPort port) {
        if (!phoneOnline) {
            port.rejectSessionOpen(DeviceAiPort.ERR_NOT_READY);
            return;
        }
        if (!isForeground()) {
            // 前台策略：后台不强拉 Activity，同时必须回 NCK 避免设备空推音频流。
            port.rejectSessionOpen(DeviceAiPort.ERR_NOT_READY);
            return;
        }
        synchronized (stateLock) {
            if (phase != SessionPhase.IDLE) {
                port.rejectSessionOpen(DeviceAiPort.ERR_BUSY);
                return;
            }
            phase = SessionPhase.OPENING;
            sessionBoundPort = port;
        }
        port.acceptSessionOpen();
        mainHandler.post(() -> launchAiCallOrRollback(port));
    }

    private boolean isForeground() {
        Activity host = topActivity;
        return startedActivityCount > 0 && host != null && !host.isFinishing() && !host.isDestroyed();
    }

    private void launchAiCallOrRollback(@NonNull DeviceAiPort port) {
        Activity host = topActivity;
        if (startedActivityCount <= 0 || host == null || host.isFinishing() || host.isDestroyed()) {
            rollbackOpening(port);
            return;
        }
        try {
            host.startActivity(AiCallActivity.intentFromDevice(host));
        } catch (RuntimeException failed) {
            rollbackOpening(port);
        }
    }

    private void rollbackOpening(@NonNull DeviceAiPort port) {
        boolean rolledBack;
        synchronized (stateLock) {
            if (phase == SessionPhase.OPENING && sessionBoundPort == port) {
                phase = SessionPhase.IDLE;
                sessionBoundPort = null;
                rolledBack = true;
            } else {
                rolledBack = false;
            }
        }
        if (rolledBack && port.isConnected()) {
            port.endSession();
        }
    }

    private void startNetworkMonitor() {
        ConnectivityManager cm = (ConnectivityManager) application.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) {
            phoneOnline = true;
            return;
        }
        connectivityManager = cm;
        phoneOnline = queryOnline(cm);
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(@NonNull Network network) {
                updateNetworkState(queryOnline(cm));
            }

            @Override
            public void onLost(@NonNull Network network) {
                updateNetworkState(queryOnline(cm));
            }

            @Override
            public void onCapabilitiesChanged(@NonNull Network network,
                                              @NonNull NetworkCapabilities caps) {
                updateNetworkState(queryOnline(cm));
            }
        };
        try {
            cm.registerDefaultNetworkCallback(networkCallback);
        } catch (RuntimeException ignored) {
            networkCallback = null;
        }
    }

    private void stopNetworkMonitor() {
        ConnectivityManager cm = connectivityManager;
        ConnectivityManager.NetworkCallback cb = networkCallback;
        connectivityManager = null;
        networkCallback = null;
        if (cm != null && cb != null) {
            try {
                cm.unregisterNetworkCallback(cb);
            } catch (RuntimeException ignored) {
            }
        }
    }

    private void updateNetworkState(boolean online) {
        if (phoneOnline == online) {
            return;
        }
        phoneOnline = online;
        for (DeviceAiPort port : aiPorts) {
            port.notifyNetworkState(online);
        }
    }

    private static boolean queryOnline(@NonNull ConnectivityManager cm) {
        try {
            Network active = cm.getActiveNetwork();
            if (active == null) {
                return false;
            }
            NetworkCapabilities caps = cm.getNetworkCapabilities(active);
            return caps != null
                    && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (RuntimeException ignored) {
            return true;
        }
    }
}
