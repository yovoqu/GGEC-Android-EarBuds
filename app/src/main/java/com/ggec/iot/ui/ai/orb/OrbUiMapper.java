package com.ggec.iot.ui.ai.orb;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.agent.AgentDualBrainView;
import com.ggec.iot.domain.ai.agent.AgentRealtimeSnapshot;
import com.ggec.iot.domain.ai.agent.AgentRealtimeView;
import com.ggec.iot.domain.ai.agent.AgentUiActivity;

/**
 * 纯函数悬浮球投影器：将领域 {@link AgentRealtimeSnapshot} + 设置开关 + UI 显隐标记
 * 按与 {@code BotPresentationMapper} 与 {@code AiCallUiState} 完全一致的唯一优先级归约为 {@link OrbUiState}：
 * {@code ERROR > CONNECTING/SUSPENDED > PAUSED > SPEAKING > THINKING > LISTENING > MUTED > OBSERVING}。
 * <ul>
 *   <li>{@link OrbVisualState#PAUSED} 与 {@link OrbVisualState#MUTED} 严格正交分离；</li>
 *   <li>闭麦（{@code muted=true}）绝不覆盖正在 {@code SPEAKING} 或 {@code THINKING} 的悬浮球态；</li>
 *   <li>静默观察态无有效回复时不弹气泡，但若 System 2 慢脑存在进行中任务或未消费洞见则可清晰呈现。</li>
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
        if (rt == null) {
            if (snapshot.wakeupActivity() == AgentUiActivity.WAKING) {
                return new OrbUiState(
                        OrbVisualState.WAKING, false, false, 0f,
                        null, false, null, false);
            }
            return OrbUiState.HIDDEN;
        }
        if (!rt.running() && rt.activity() != AgentUiActivity.ERROR) {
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
        AgentDualBrainView dualBrain = snapshot.dualBrain();
        AgentDualBrainView.TaskItem activeSlowTask = dualBrain.primaryActiveTask();

        AgentUiActivity act = rt.activity();
        // 严格统一优先级：ERROR > CONNECTING/SUSPENDED > PAUSED > SPEAKING > THINKING > LISTENING > MUTED > OBSERVING
        if (act == AgentUiActivity.ERROR) {
            visual = OrbVisualState.ERROR;
            String detail = clean(rt.errorDetail());
            assistantText = detail != null ? detail : clean(errorHint);
            showAssistant = !bubbleDismissed && assistantText != null;
        } else if (act == AgentUiActivity.CONNECTING) {
            visual = OrbVisualState.CONNECTING;
            assistantText = clean(connectingHint);
            showAssistant = !bubbleDismissed && assistantText != null;
        } else if (act == AgentUiActivity.SUSPENDED) {
            visual = OrbVisualState.SUSPENDED;
        } else if (rt.paused() || act == AgentUiActivity.PAUSED) {
            visual = OrbVisualState.PAUSED;
        } else if (act == AgentUiActivity.SPEAKING) {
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
        } else if (act == AgentUiActivity.THINKING) {
            visual = OrbVisualState.THINKING;
            if (!bubbleDismissed) {
                String effectiveUser = liveUser != null ? liveUser : heldUser;
                if (showUserBubbleWithReply && effectiveUser != null) {
                    userText = effectiveUser;
                    showUser = true;
                }
                assistantText = clean(thinkingHint);
                showAssistant = assistantText != null;
            }
        } else if (rt.muted() || act == AgentUiActivity.MUTED) {
            visual = OrbVisualState.MUTED;
        } else {
            switch (act) {
                case STANDBY -> visual = OrbVisualState.WAKEUP_STANDBY;
                case WAKING -> visual = OrbVisualState.WAKING;
                case CONNECTED_READY -> {
                    visual = OrbVisualState.CONNECTED_READY;
                    if (!bubbleDismissed) {
                        if (heldAssistant != null) {
                            assistantText = heldAssistant;
                            showAssistant = true;
                            if (showUserBubbleWithReply && heldUser != null) {
                                userText = heldUser;
                                showUser = true;
                            }
                        } else if (activeSlowTask != null) {
                            assistantText = clean(activeSlowTask.progressSummary() != null
                                    ? activeSlowTask.progressSummary()
                                    : activeSlowTask.goal());
                            showAssistant = assistantText != null;
                        }
                    }
                }
                case SILENT_LISTENING -> {
                    visual = rt.visualStreamActive()
                            ? OrbVisualState.VISUAL_OBSERVING
                            : OrbVisualState.SILENT_LISTENING;
                    if (!bubbleDismissed) {
                        if (heldAssistant != null) {
                            assistantText = heldAssistant;
                            showAssistant = true;
                            if (showUserBubbleWithReply && heldUser != null) {
                                userText = heldUser;
                                showUser = true;
                            }
                        } else if (activeSlowTask != null) {
                            assistantText = clean(activeSlowTask.progressSummary() != null
                                    ? activeSlowTask.progressSummary()
                                    : activeSlowTask.goal());
                            showAssistant = assistantText != null;
                        }
                    }
                }
                case LISTENING -> {
                    visual = OrbVisualState.LISTENING_ACTIVE;
                    if (!bubbleDismissed) {
                        String effectiveUser = liveUser != null ? liveUser : heldUser;
                        if (showUserBubbleWithReply && effectiveUser != null) {
                            userText = effectiveUser;
                            showUser = true;
                        } else if (effectiveUser == null) {
                            assistantText = clean(listeningHint);
                            showAssistant = assistantText != null;
                        }
                    }
                }
                case IDLE, ENDED, MUTED, PAUSED, ERROR, CONNECTING, SUSPENDED, SPEAKING, THINKING ->
                        visual = OrbVisualState.HIDDEN;
            }
        }

        return new OrbUiState(
                visual,
                rt.visualStreamActive(),
                rt.muted(),
                rt.paused(),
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
