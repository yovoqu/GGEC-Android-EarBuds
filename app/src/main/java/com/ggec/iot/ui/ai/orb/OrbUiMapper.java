package com.ggec.iot.ui.ai.orb;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.agent.AgentRealtimeSnapshot;
import com.ggec.iot.domain.ai.agent.AgentRealtimeView;
import com.ggec.iot.domain.ai.agent.AgentUiActivity;

/**
 * 纯函数悬浮球投影器：将领域 {@link AgentRealtimeSnapshot} + 设置开关 + UI 显隐标记
 * 归约为 9 态 {@link OrbUiState}（含上下双气泡：用户消息 + 助手回复）。
 * <ul>
 *   <li>静默感知态（OBSERVING）且无有效回复时，绝不弹出任何气泡；</li>
 *   <li>当 {@code showUserBubbleWithReply=true} 时同时上下展示用户消息与助手回复气泡；</li>
 *   <li>关闭时仅展示助手回复气泡。</li>
 * </ul>
 */
public final class OrbUiMapper {

    private OrbUiMapper() {
    }

    @NonNull
    public static OrbUiState map(
            @NonNull AgentRealtimeSnapshot snapshot,
            boolean hideForCurrentScreen,
            boolean bubbleDismissed,
            boolean showUserBubbleWithReply,
            @Nullable String holdUserText,
            @Nullable String holdAssistantText,
            @Nullable String connectingHint,
            @Nullable String listeningHint,
            @Nullable String thinkingHint,
            @Nullable String errorHint) {
        if (hideForCurrentScreen || !snapshot.globalEnabled()) {
            return OrbUiState.HIDDEN;
        }
        AgentRealtimeView rt = snapshot.activeRealtime();
        if (rt == null || (!rt.running() && rt.activity() != AgentUiActivity.ERROR)) {
            return OrbUiState.HIDDEN;
        }

        OrbVisualState visual = OrbVisualState.HIDDEN;
        String userText = null;
        boolean showUser = false;
        String assistantText = null;
        boolean showAssistant = false;

        String liveUser = clean(rt.liveUserText());
        String liveAssistant = clean(rt.liveAssistantText());
        String heldUser = clean(holdUserText);
        String heldAssistant = clean(holdAssistantText);

        if (rt.muted() || rt.activity() == AgentUiActivity.MUTED) {
            visual = OrbVisualState.MUTED;
        } else {
            switch (rt.activity()) {
                case CONNECTING -> {
                    visual = OrbVisualState.CONNECTING;
                    assistantText = clean(connectingHint);
                    showAssistant = !bubbleDismissed && assistantText != null;
                }
                case OBSERVING -> {
                    visual = rt.visualStreamActive()
                            ? OrbVisualState.AMBIENT_OBSERVING
                            : OrbVisualState.AMBIENT_IDLE;
                    // 静默消息默认不弹出气泡；仅在语音播报完成后的停留窗口内保留刚刚播放完的回复气泡。
                    if (!bubbleDismissed && heldAssistant != null) {
                        assistantText = heldAssistant;
                        showAssistant = true;
                        if (showUserBubbleWithReply && heldUser != null) {
                            userText = heldUser;
                            showUser = true;
                        }
                    }
                }
                case LISTENING -> {
                    visual = OrbVisualState.LISTENING_ACTIVE;
                    if (!bubbleDismissed) {
                        if (showUserBubbleWithReply && liveUser != null) {
                            userText = liveUser;
                            showUser = true;
                        } else if (liveUser == null) {
                            assistantText = clean(listeningHint);
                            showAssistant = assistantText != null;
                        }
                    }
                }
                case THINKING -> {
                    visual = OrbVisualState.THINKING;
                    if (!bubbleDismissed) {
                        if (showUserBubbleWithReply && liveUser != null) {
                            userText = liveUser;
                            showUser = true;
                        }
                        assistantText = clean(thinkingHint);
                        showAssistant = assistantText != null;
                    }
                }
                case SPEAKING -> {
                    visual = OrbVisualState.SPEAKING;
                    if (!bubbleDismissed) {
                        String effectiveUser = liveUser != null ? liveUser : heldUser;
                        if (showUserBubbleWithReply && effectiveUser != null) {
                            userText = effectiveUser;
                            showUser = true;
                        }
                        assistantText = liveAssistant != null ? liveAssistant : heldAssistant;
                        showAssistant = assistantText != null;
                    }
                }
                case ERROR -> {
                    visual = OrbVisualState.ERROR;
                    String detail = clean(rt.errorDetail());
                    assistantText = detail != null ? detail : clean(errorHint);
                    showAssistant = !bubbleDismissed && assistantText != null;
                }
                case SUSPENDED -> visual = OrbVisualState.MUTED;
                case IDLE, MUTED -> visual = OrbVisualState.HIDDEN;
            }
        }

        return new OrbUiState(
                visual,
                rt.visualStreamActive(),
                rt.muted(),
                rt.audioLevel(),
                userText,
                showUser,
                assistantText,
                showAssistant);
    }

    @Nullable
    private static String clean(@Nullable String text) {
        if (text == null) {
            return null;
        }
        String t = text.trim();
        return t.isEmpty() ? null : t;
    }
}
