package com.ggec.iot.ui.ai.orb;

import android.app.Activity;
import android.app.Application;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.agent.AgentRealtimePort;
import com.ggec.iot.domain.ai.agent.AgentRealtimeSnapshot;
import com.ggec.iot.domain.ai.agent.AgentRealtimeView;
import com.ggec.iot.domain.ai.agent.AgentUiActivity;
import com.ggec.iot.domain.ai.port.Subscription;
import com.ggec.iot.domain.ai.usecase.ObserveAiSettings;
import com.ggec.iot.ui.ai.call.AiCallActivity;
import com.ggec.iot.ui.ai.call.AiCallUiState;
import com.ggec.iot.ui.ai.common.AiMessages;
import com.ggec.iot.ui.splash.SplashActivity;

import java.util.Objects;

/**
 * 纯 UI 表面显隐协调器（与 `:biz_agent` 运行时彻底解耦）：
 * <ul>
 *   <li>在 {@link AiCallActivity} 与 {@link SplashActivity} 前台时自动隐藏悬浮球，切回其他页瞬时恢复；</li>
 *   <li>点击悬浮球/气泡打开全屏通话页（底层由 `:biz_agent` 零断连热交接复用同一活连接）；</li>
 *   <li>订阅 AI 设置项「气泡显示用户消息」，动态控制上下双气泡或仅显示助手气泡；</li>
 *   <li>播报完全结束后再启动 6 秒自动淡出定时器；新轮次开始立即清空上一轮停留文本。</li>
 * </ul>
 */
public final class AiSurfaceCoordinator {

    private static final long BUBBLE_AUTO_HIDE_MS = 6_000L;

    private final Application application;
    private final AgentRealtimePort realtimePort;
    private final ObserveAiSettings observeSettings;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final AiOrbOverlayHost.DockPosition dockPosition = new AiOrbOverlayHost.DockPosition();

    @Nullable
    private Subscription hostSubscription;
    @Nullable
    private Subscription settingsSubscription;
    @Nullable
    private Activity resumedActivity;
    @Nullable
    private Activity overlayActivity;
    @Nullable
    private AiOrbOverlayHost overlayHost;
    private AgentRealtimeSnapshot latestSnapshot = AgentRealtimeSnapshot.INITIAL;
    private boolean showUserBubbleWithReply = true;
    private boolean bubbleDismissed;
    @Nullable
    private String holdUserText;
    @Nullable
    private String holdAssistantText;
    @Nullable
    private AgentUiActivity lastActivityState;
    private boolean started;

    private final Runnable autoHideBubbleTask = () -> {
        bubbleDismissed = true;
        holdUserText = null;
        holdAssistantText = null;
        renderNow();
    };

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
            @NonNull ObserveAiSettings observeSettings) {
        this.application = Objects.requireNonNull(application, "application");
        this.realtimePort = Objects.requireNonNull(realtimePort, "realtimePort");
        this.observeSettings = Objects.requireNonNull(observeSettings, "observeSettings");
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
        hostSubscription = realtimePort.observeRealtime(snapshot -> mainHandler.post(() -> onSnapshot(snapshot)));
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
        resumedActivity = null;
        detachOverlay();
    }

    private void onSnapshot(@NonNull AgentRealtimeSnapshot snapshot) {
        latestSnapshot = snapshot;
        AgentRealtimeView rt = snapshot.activeRealtime();
        AgentUiActivity nextAct = rt != null ? rt.activity() : AgentUiActivity.IDLE;

        if (rt != null) {
            if (nextAct == AgentUiActivity.LISTENING || nextAct == AgentUiActivity.THINKING
                    || nextAct == AgentUiActivity.SPEAKING) {
                String u = latestTextForRole(rt, true);
                if (u != null) {
                    holdUserText = u;
                }
            }
            if (nextAct == AgentUiActivity.SPEAKING) {
                String a = latestTextForRole(rt, false);
                if (a != null) {
                    holdAssistantText = a;
                }
            }
        }

        if (nextAct != lastActivityState) {
            mainHandler.removeCallbacks(autoHideBubbleTask);
            if (nextAct == AgentUiActivity.LISTENING
                    || nextAct == AgentUiActivity.CONNECTING
                    || nextAct == AgentUiActivity.ERROR) {
                bubbleDismissed = false;
                holdUserText = null;
                holdAssistantText = null;
            } else if (nextAct == AgentUiActivity.THINKING) {
                bubbleDismissed = false;
                holdAssistantText = null;
            } else if (nextAct == AgentUiActivity.SPEAKING) {
                bubbleDismissed = false;
            } else if (lastActivityState == AgentUiActivity.SPEAKING && holdAssistantText != null) {
                // 此时 AudioTrack 已真实播完（由 RealtimeRunner 排空后才退出 SPEAKING），开始 6s 淡出计时。
                mainHandler.postDelayed(autoHideBubbleTask, BUBBLE_AUTO_HIDE_MS);
            } else if (nextAct == AgentUiActivity.IDLE || nextAct == AgentUiActivity.ENDED) {
                holdUserText = null;
                holdAssistantText = null;
            }
            lastActivityState = nextAct;
        }
        renderNow();
    }

    @Nullable
    private static String latestTextForRole(@NonNull AgentRealtimeView rt, boolean user) {
        String live = user ? rt.liveUserText() : rt.liveAssistantText();
        if (live != null && !live.isBlank()) {
            return live.trim();
        }
        var turns = rt.turns();
        for (int i = turns.size() - 1; i >= 0; i--) {
            var turn = turns.get(i);
            if (turn.user() == user && !turn.text().isBlank()) {
                return turn.text().trim();
            }
        }
        return null;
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
        OrbUiState uiState = OrbUiMapper.map(
                latestSnapshot,
                hideForScreen,
                bubbleDismissed,
                showUserBubbleWithReply,
                holdUserText,
                holdAssistantText,
                application.getString(R.string.ai_call_phase_connecting),
                application.getString(R.string.ai_call_phase_listening),
                application.getString(thinkingRes),
                application.getString(errorRes));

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
                    bubbleDismissed = true;
                    holdUserText = null;
                    holdAssistantText = null;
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
