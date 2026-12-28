package com.ggec.iot.provider.biz_agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.agent.AgentUiActivity;
import com.ggec.iot.domain.ai.bot.BotVisualState;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.AgentTurnState;
import com.yovo.biz_agent.model.session.AudioGateState;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.session.SessionPhase;
import com.yovo.biz_agent.model.session.TransportState;
import com.yovo.biz_agent.model.wakeup.WakeupStandbyStatus;

/**
 * 纯无状态投影器（防火墙边界适配器）：
 * 严格单向地将 {@code :biz_agent} 纯内核运行事实（{@link SessionPhase} × {@link TransportState} ×
 * {@link AgentTurnState} × {@link AudioGateState}）投影为 GGEC Bot 前端表现态（{@link BotVisualState}
 * 与 {@link AgentUiActivity}），内核零 UI 概念耦合。
 */
final class BotPresentationMapper {

    private BotPresentationMapper() {
    }

    /** 将内核会话事实投影为 GGEC Bot 7 核心态（+ ERROR）。 */
    @NonNull
    static BotVisualState projectBotVisualState(@Nullable AgentSessionSnapshot s) {
        if (s == null) {
            return BotVisualState.SLEEPING;
        }
        if (s.sessionPhase() == SessionPhase.STANDBY) {
            return s.error() != null ? BotVisualState.ERROR : BotVisualState.SLEEPING;
        }
        if (s.sessionPhase() == SessionPhase.PAUSED) {
            return BotVisualState.PAUSED;
        }
        if (s.audioGate() == AudioGateState.HOLDING) {
            return BotVisualState.LISTENING;
        }
        if (s.transportState() == TransportState.CONNECTING
                || s.transportState() == TransportState.RECONNECTING) {
            return BotVisualState.CONNECTING;
        }
        if (s.transportState() == TransportState.DISCONNECTED) {
            return s.error() != null ? BotVisualState.ERROR : BotVisualState.SLEEPING;
        }
        return switch (s.turnState()) {
            case SPEAKING -> BotVisualState.SPEAKING;
            case THINKING -> BotVisualState.THINKING;
            case IDLE -> {
                if (s.audioGate() == AudioGateState.MUTED || s.muted()) {
                    yield BotVisualState.PAUSED;
                }
                if (s.userSpeaking()) {
                    yield BotVisualState.LISTENING;
                }
                if (s.mode() == RealtimeSessionMode.AMBIENT_COMPANION
                        || s.mode() == RealtimeSessionMode.TOUCH_TO_TALK) {
                    yield BotVisualState.OBSERVING;
                }
                yield BotVisualState.LISTENING;
            }
        };
    }

    /** 将内核会话事实投影为细粒度 UI 活动态，驱动现有悬浮球与通话页动效。 */
    @NonNull
    static AgentUiActivity projectUiActivity(@Nullable AgentSessionSnapshot s) {
        if (s == null) {
            return AgentUiActivity.IDLE;
        }
        if (s.sessionPhase() == SessionPhase.STANDBY) {
            return s.error() != null ? AgentUiActivity.ERROR : AgentUiActivity.ENDED;
        }
        if (s.sessionPhase() == SessionPhase.PAUSED) {
            return AgentUiActivity.PAUSED;
        }
        if (s.audioGate() == AudioGateState.HOLDING) {
            return AgentUiActivity.LISTENING;
        }
        if (s.transportState() == TransportState.CONNECTING) {
            return AgentUiActivity.CONNECTING;
        }
        if (s.transportState() == TransportState.RECONNECTING) {
            return AgentUiActivity.SUSPENDED;
        }
        if (s.transportState() == TransportState.DISCONNECTED) {
            return s.error() != null ? AgentUiActivity.ERROR : AgentUiActivity.ENDED;
        }
        return switch (s.turnState()) {
            case SPEAKING -> AgentUiActivity.SPEAKING;
            case THINKING -> AgentUiActivity.THINKING;
            case IDLE -> {
                if (s.audioGate() == AudioGateState.MUTED || s.muted()) {
                    yield AgentUiActivity.MUTED;
                }
                if (s.userSpeaking()) {
                    yield AgentUiActivity.LISTENING;
                }
                if ((s.mode() == RealtimeSessionMode.SINGLE_TURN_QA
                        || s.mode() == RealtimeSessionMode.TOUCH_TO_TALK)
                        && s.audioGate() == AudioGateState.GATED) {
                    yield AgentUiActivity.CONNECTED_READY;
                }
                if (s.mode() == RealtimeSessionMode.AMBIENT_COMPANION) {
                    yield AgentUiActivity.SILENT_LISTENING;
                }
                yield AgentUiActivity.LISTENING;
            }
        };
    }

    @NonNull
    static AgentUiActivity projectStandbyActivity(@NonNull WakeupStandbyStatus status) {
        return switch (status) {
            case DORMANT -> AgentUiActivity.IDLE;
            case ARMED -> AgentUiActivity.STANDBY;
            case VERIFYING -> AgentUiActivity.WAKING;
        };
    }
}
