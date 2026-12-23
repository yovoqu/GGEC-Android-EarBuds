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
 *   <li>监听系统网络变化并向所有支持 AI 会话的设备同步联网状态（CmdNetwork）；</li>
 *   <li>响应设备主动发起的 AI 会话请求（CmdAiSessionOpen/Stop/Status），前台自动拉起 {@link AiCallActivity}；</li>
 *   <li>对外统一提供当前生效的 {@link AiAudioTransportMode} 与 {@link AiToolRuntime}，隔离具体设备实现。</li>
 * </ul>
 */
public final class DeviceAiSessionCoordinator {

    public interface CallTerminationListener {
        void onDeviceEndedSession();
    }

    private final Application application;
    private final List<DeviceAiPort> aiPorts;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final List<Subscription> eventSubscriptions = new ArrayList<>();
    private final CopyOnWriteArrayList<CallTerminationListener> terminationListeners =
            new CopyOnWriteArrayList<>();

    @Nullable
    private ConnectivityManager connectivityManager;
    @Nullable
    private ConnectivityManager.NetworkCallback networkCallback;
    private volatile boolean phoneOnline = true;
    private volatile boolean callActive;
    private int startedActivityCount;
    @Nullable
    private Activity topActivity;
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
            DeviceAiPort active = activeConnectedPort();
            return active != null ? active.tools() : List.of();
        }

        @Override
        public void execute(@NonNull String name,
                            @NonNull String argumentsJson,
                            @NonNull Consumer<AiToolResult> callback) {
            DeviceAiPort active = activeConnectedPort();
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
        callActive = false;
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
        DeviceAiPort active = activeConnectedPort();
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

    public void onCallStarted() {
        callActive = true;
    }

    /**
     * 通话结束时调用。
     *
     * @param notifyDevice true 表示由 App 主动挂断，需要向设备发送 CmdAiSessionEnd
     */
    public void onCallEnded(boolean notifyDevice) {
        boolean wasActive = callActive;
        callActive = false;
        if (notifyDevice && wasActive) {
            DeviceAiPort active = activeConnectedPort();
            if (active != null) {
                active.endSession();
            }
        }
    }

    private void onDeviceSessionEvent(@NonNull DeviceAiPort port,
                                      @NonNull DeviceAiPort.SessionEvent event) {
        if (event instanceof DeviceAiPort.SessionEvent.OpenRequested) {
            if (!phoneOnline) {
                port.rejectSessionOpen(DeviceAiPort.ERR_NOT_READY);
                return;
            }
            if (callActive) {
                port.rejectSessionOpen(DeviceAiPort.ERR_BUSY);
                return;
            }
            port.acceptSessionOpen();
            mainHandler.post(this::launchAiCallIfForeground);
            return;
        }
        if (event instanceof DeviceAiPort.SessionEvent.StopRequested
                || (event instanceof DeviceAiPort.SessionEvent.StatusChanged status && status.status() == 0)) {
            callActive = false;
            mainHandler.post(() -> {
                for (CallTerminationListener listener : terminationListeners) {
                    listener.onDeviceEndedSession();
                }
            });
        }
    }

    private void launchAiCallIfForeground() {
        Activity host = topActivity;
        if (startedActivityCount <= 0 || host == null || host.isFinishing() || host.isDestroyed()) {
            // 按约定：后台不强拉 Activity，仅前台自动打开 AiCallActivity。
            return;
        }
        if (host instanceof AiCallActivity) {
            return;
        }
        host.startActivity(AiCallActivity.intentFromDevice(host));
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
