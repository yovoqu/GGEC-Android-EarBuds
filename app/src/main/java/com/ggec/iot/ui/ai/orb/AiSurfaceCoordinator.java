package com.ggec.iot.ui.ai.orb;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.agent.AgentControlPort;
import com.ggec.iot.domain.ai.agent.AgentRealtimePort;
import com.ggec.iot.domain.ai.agent.AgentRealtimeSnapshot;
import com.ggec.iot.domain.ai.agent.AgentRealtimeView;
import com.ggec.iot.domain.ai.agent.AiProactiveNotification;
import com.ggec.iot.domain.ai.model.AiCompanionPreferences;
import com.ggec.iot.domain.ai.port.ProactiveNotificationPort;
import com.ggec.iot.domain.ai.port.Subscription;
import com.ggec.iot.domain.ai.usecase.ObserveAiSettings;
import com.ggec.iot.ui.ai.call.AiCallActivity;
import com.ggec.iot.ui.ai.call.AiCallUiState;
import com.ggec.iot.ui.ai.common.AiMessages;
import com.ggec.iot.ui.splash.SplashActivity;

import java.util.Objects;

/**
 * 纯 Android 生命周期与定时器宿主协调器（零气泡业务状态机逻辑）：
 * <ul>
 *   <li>在 {@link AiCallActivity} 与 {@link SplashActivity} 前台时自动隐藏悬浮球，切回其他页瞬时恢复；</li>
 *   <li>将快照、前后台可见性、用户侧滑与单调时钟事件统一委派给纯状态机 {@link OrbBubbleStateMachine}，
 *       经 {@link OrbUiMapper} 合成不可变 {@link OrbUiState} 交由 {@link AiOrbOverlayHost} 渲染；</li>
 *   <li>依据状态机返回的精确到期时间 {@code remainingDelayMs(nowMs)} 调度单一定时器，杜绝气泡永久驻留。</li>
 * </ul>
 */
public final class AiSurfaceCoordinator {

    private final Application application;
    private final AgentRealtimePort realtimePort;
    private final AgentControlPort controlPort;
    private final ObserveAiSettings observeSettings;
    private final ProactiveNotificationPort proactiveNotificationPort;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AiOrbOverlayHost.DockPosition dockPosition = new AiOrbOverlayHost.DockPosition();
    private final OrbBubbleStateMachine bubbleStateMachine = new OrbBubbleStateMachine();

    @Nullable
    private Subscription hostSubscription;
    @Nullable
    private Subscription settingsSubscription;
    @Nullable
    private Subscription proactiveSubscription;
    @Nullable
    private Activity resumedActivity;
    @Nullable
    private Activity overlayActivity;
    @Nullable
    private AiOrbOverlayHost overlayHost;
    private AgentRealtimeSnapshot latestSnapshot = AgentRealtimeSnapshot.INITIAL;
    private boolean showUserBubbleWithReply = true;
    private boolean started;

    private final Runnable bubbleExpiryTask = this::renderNow;

    private final Application.ActivityLifecycleCallbacks lifecycleCallbacks =
            new Application.ActivityLifecycleCallbacks() {
                @Override
                public void onActivityCreated(@NonNull Activity activity, @Nullable Bundle savedInstanceState) {
                }

                @Override
                public void onActivityStarted(@NonNull Activity activity) {
                }

                @Override
                public void onActivityResumed(@NonNull Activity activity) {
                    resumedActivity = activity;
                    renderNow();
                }

                @Override
                public void onActivityPaused(@NonNull Activity activity) {
                    if (activity == resumedActivity) {
                        resumedActivity = null;
                    }
                    if (activity == overlayActivity) {
                        detachOverlay();
                    }
                }

                @Override
                public void onActivityStopped(@NonNull Activity activity) {
                    if (activity == resumedActivity) {
                        resumedActivity = null;
                    }
                }

                @Override
                public void onActivitySaveInstanceState(@NonNull Activity activity, @NonNull Bundle outState) {
                }

                @Override
                public void onActivityDestroyed(@NonNull Activity activity) {
                    if (activity == overlayActivity) {
                        detachOverlay();
                    }
                    if (activity == resumedActivity) {
                        resumedActivity = null;
                    }
                }
            };

    public AiSurfaceCoordinator(
            @NonNull Application application,
            @NonNull AgentRealtimePort realtimePort,
            @NonNull AgentControlPort controlPort,
            @NonNull ObserveAiSettings observeSettings,
            @NonNull ProactiveNotificationPort proactiveNotificationPort) {
        this.application = Objects.requireNonNull(application, "application");
        this.realtimePort = Objects.requireNonNull(realtimePort, "realtimePort");
        this.controlPort = Objects.requireNonNull(controlPort, "controlPort");
        this.observeSettings = Objects.requireNonNull(observeSettings, "observeSettings");
        this.proactiveNotificationPort = Objects.requireNonNull(
                proactiveNotificationPort, "proactiveNotificationPort");
    }

    public void start() {
        if (started) {
            return;
        }
        started = true;
        application.registerActivityLifecycleCallbacks(lifecycleCallbacks);
        settingsSubscription = observeSettings.execute(settings ->
                mainHandler.post(() -> {
                    boolean next = settings.preferences().showUserBubbleWithReply();
                    if (showUserBubbleWithReply != next) {
                        showUserBubbleWithReply = next;
                        renderNow();
                    }
                }));
        hostSubscription = realtimePort.observeRealtime(snapshot -> mainHandler.post(() -> {
            latestSnapshot = snapshot;
            renderNow();
        }));
        proactiveSubscription = controlPort.observeProactiveNotifications(notification ->
                mainHandler.post(() -> handleProactiveNotification(notification)));
    }

    public void release() {
        if (!started) {
            return;
        }
        started = false;
        mainHandler.removeCallbacksAndMessages(null);
        application.unregisterActivityLifecycleCallbacks(lifecycleCallbacks);
        if (hostSubscription != null) {
            hostSubscription.cancel();
            hostSubscription = null;
        }
        if (settingsSubscription != null) {
            settingsSubscription.cancel();
            settingsSubscription = null;
        }
        if (proactiveSubscription != null) {
            proactiveSubscription.cancel();
            proactiveSubscription = null;
        }
        bubbleStateMachine.reset();
        resumedActivity = null;
        detachOverlay();
    }

    private void handleProactiveNotification(@NonNull AiProactiveNotification notification) {
        if (!started || !latestSnapshot.globalEnabled()) {
            return;
        }
        Activity current = resumedActivity;
        if (current == null) {
            if (notification.channels().contains(AiCompanionPreferences.DeliveryChannel.SYSTEM_NOTIFICATION)) {
                proactiveNotificationPort.showProactiveNotification(notification);
            }
            return;
        }
        boolean blockedForegroundScreen = current instanceof AiCallActivity
                || current instanceof SplashActivity
                || current.isFinishing()
                || current.isDestroyed();
        if (!blockedForegroundScreen
                && notification.channels().contains(AiCompanionPreferences.DeliveryChannel.ORB_MICRO_BUBBLE)) {
            bubbleStateMachine.pushProactiveBubble(
                    notification.eventId(),
                    notification.message(),
                    SystemClock.elapsedRealtime());
            renderNow();
        }
    }

    private void renderNow() {
        Activity current = resumedActivity;
        boolean hideForScreen = current == null
                || current instanceof AiCallActivity
                || current instanceof SplashActivity;
        AgentRealtimeView activeRt = latestSnapshot.activeRealtime();
        int thinkingRes = activeRt != null
                ? AiCallUiState.titleResForActivity(activeRt.activityView())
                : R.string.ai_call_phase_thinking;
        int errorRes = (activeRt != null && activeRt.errorKind() != null)
                ? AiMessages.failure(activeRt.errorKind())
                : R.string.ai_call_phase_failed;

        long nowMs = SystemClock.elapsedRealtime();
        OrbBubbleStateMachine.StatusHints hints = new OrbBubbleStateMachine.StatusHints(
                application.getString(R.string.ai_call_phase_connecting),
                application.getString(R.string.ai_call_phase_listening),
                application.getString(thinkingRes),
                application.getString(errorRes));

        OrbBubbleStateMachine.BubbleContent bubble = bubbleStateMachine.update(
                latestSnapshot,
                hideForScreen,
                showUserBubbleWithReply,
                nowMs,
                hints);

        mainHandler.removeCallbacks(bubbleExpiryTask);
        long expiryDelayMs = bubble.remainingDelayMs(nowMs);
        if (expiryDelayMs > 0L) {
            mainHandler.postDelayed(bubbleExpiryTask, expiryDelayMs);
        }

        OrbUiState uiState = OrbUiMapper.map(latestSnapshot, hideForScreen, bubble);
        if (!uiState.isVisible() || current == null || current.isFinishing() || current.isDestroyed()) {
            detachOverlay();
            return;
        }
        if (overlayActivity != current || overlayHost == null) {
            detachOverlay();
            overlayActivity = current;
            overlayHost = new AiOrbOverlayHost(current, dockPosition, new AiOrbOverlayHost.Actions() {
                @Override
                public void onTapOrb() {
                    Activity host = resumedActivity;
                    if (host != null && !host.isFinishing()) {
                        host.startActivity(AiCallActivity.intentFromDevice(host));
                    }
                }

                @Override
                public void onTogglePause() {
                    AgentRealtimeView rt = latestSnapshot.activeRealtime();
                    realtimePort.setVoicePaused(rt == null || !rt.paused());
                }

                @Override
                public void onToggleMute() {
                    AgentRealtimeView rt = latestSnapshot.activeRealtime();
                    realtimePort.setVoiceMuted(rt == null || !rt.muted());
                }

                @Override
                public void onInterrupt() {
                    realtimePort.interruptVoice();
                }

                @Override
                public void onStopSession() {
                    realtimePort.hangUpVoiceCall();
                }

                @Override
                public void onSwipeDismissBubble() {
                    bubbleStateMachine.onUserDismiss(latestSnapshot);
                    renderNow();
                }
            });
        }
        overlayHost.render(uiState);
    }

    private void detachOverlay() {
        if (overlayHost != null) {
            overlayHost.detach();
            overlayHost = null;
        }
        overlayActivity = null;
    }
}
