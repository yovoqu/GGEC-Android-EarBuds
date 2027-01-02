package com.ggec.iot.ui.ai.orb;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.agent.AgentRealtimeSnapshot;
import com.ggec.iot.domain.ai.agent.AgentRealtimeView;
import com.ggec.iot.domain.ai.agent.AgentUiActivity;

/**
 * 纯无状态悬浮球投影器：
 * <ul>
 *   <li>将领域 {@link AgentRealtimeSnapshot} 按与 {@code BotPresentationMapper} / {@code AiCallUiState}
 *       完全一致的唯一优先级归约为悬浮球视觉态 {@link OrbVisualState}：
 *       {@code ERROR > CONNECTING/SUSPENDED > PAUSED > SPEAKING > THINKING > LISTENING > MUTED > OBSERVING}；</li>
 *   <li>将气泡瞬态呈现决策完全交由 {@link OrbBubbleStateMachine} 独立治理，本类仅做纯合成输出 {@link OrbUiState}，
 *       彻底消除常态视觉态与瞬态气泡之间的职责耦合。</li>
 * </ul>
 */
public final class OrbUiMapper {

    private OrbUiMapper() {
    }

    @NonNull
    public static OrbUiState map(
            @NonNull AgentRealtimeSnapshot snapshot,
            boolean hideForCurrentScreen,
            @NonNull OrbBubbleStateMachine.BubbleContent bubble) {
        if (hideForCurrentScreen || !snapshot.globalEnabled()) {
            return OrbUiState.HIDDEN;
        }
        boolean hasProactiveBubble = bubble.phase() == OrbBubbleStateMachine.Phase.PROACTIVE_MICRO_BUBBLE
                && bubble.hasVisibleContent();
        AgentRealtimeView rt = snapshot.activeRealtime();
        if (rt == null) {
            if (hasProactiveBubble) {
                return new OrbUiState(
                        OrbVisualState.CONNECTED_READY, false, false, false, 0f,
                        null, false, bubble.assistantText(), true);
            }
            if (snapshot.wakeupActivity() == AgentUiActivity.WAKING) {
                return new OrbUiState(
                        OrbVisualState.WAKING, false, false, false, 0f,
                        null, false, null, false);
            }
            return OrbUiState.HIDDEN;
        }
        if (!rt.running() && rt.activity() != AgentUiActivity.ERROR) {
            if (hasProactiveBubble) {
                return new OrbUiState(
                        OrbVisualState.CONNECTED_READY, false, false, false, 0f,
                        null, false, bubble.assistantText(), true);
            }
            return OrbUiState.HIDDEN;
        }

        OrbVisualState visual = projectVisualState(rt);
        if (visual == OrbVisualState.HIDDEN && hasProactiveBubble) {
            visual = OrbVisualState.CONNECTED_READY;
        }
        return new OrbUiState(
                visual,
                rt.visualStreamActive(),
                rt.muted(),
                rt.paused(),
                rt.audioLevel(),
                bubble.showUser() ? bubble.userText() : null,
                bubble.showUser(),
                bubble.showAssistant() ? bubble.assistantText() : null,
                bubble.showAssistant());
    }

    @NonNull
    static OrbVisualState projectVisualState(@NonNull AgentRealtimeView rt) {
        AgentUiActivity act = rt.activity();
        // 严格统一优先级：ERROR > CONNECTING/SUSPENDED > PAUSED > SPEAKING > THINKING > LISTENING > MUTED > OBSERVING
        if (act == AgentUiActivity.ERROR) {
            return OrbVisualState.ERROR;
        }
        if (act == AgentUiActivity.CONNECTING) {
            return OrbVisualState.CONNECTING;
        }
        if (act == AgentUiActivity.SUSPENDED) {
            return OrbVisualState.SUSPENDED;
        }
        if (rt.paused() || act == AgentUiActivity.PAUSED) {
            return OrbVisualState.PAUSED;
        }
        if (act == AgentUiActivity.SPEAKING) {
            return OrbVisualState.SPEAKING;
        }
        if (act == AgentUiActivity.THINKING) {
            return OrbVisualState.THINKING;
        }
        if (act == AgentUiActivity.LISTENING) {
            return OrbVisualState.LISTENING_ACTIVE;
        }
        if (rt.muted() || act == AgentUiActivity.MUTED) {
            return OrbVisualState.MUTED;
        }
        return switch (act) {
            case STANDBY -> OrbVisualState.WAKEUP_STANDBY;
            case WAKING -> OrbVisualState.WAKING;
            case CONNECTED_READY -> OrbVisualState.CONNECTED_READY;
            case SILENT_LISTENING -> rt.visualStreamActive()
                    ? OrbVisualState.VISUAL_OBSERVING
                    : OrbVisualState.SILENT_LISTENING;
            case IDLE, ENDED, LISTENING, MUTED, PAUSED, ERROR, CONNECTING, SUSPENDED, SPEAKING, THINKING ->
                    OrbVisualState.HIDDEN;
        };
    }
}
