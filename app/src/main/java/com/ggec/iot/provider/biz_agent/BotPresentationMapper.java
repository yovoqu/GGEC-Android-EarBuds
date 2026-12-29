package com.ggec.iot.provider.biz_agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.agent.AgentUiActivity;
import com.ggec.iot.domain.ai.bot.BotVisualState;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.AgentTurnState;
import com.yovo.biz_agent.model.session.AudioGateState;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.session.SessionPhase;
import com.yovo.biz_agent.model.session.TransportState;
import com.yovo.biz_agent.model.wakeup.WakeupStandbyStatus;

/**
 * 纯无状态投影器（防火墙边界适配器）：
 * 严格单向地按确定性优先级投影 {@code :biz_agent} 纯内核运行事实为 GGEC Bot 前端表现态：
 * {@code ERROR > CONNECTING/RECONNECTING > PAUSED > SPEAKING > THINKING > LISTENING(incl. HOLDING) > OBSERVING > SLEEPING}。
 * {@code MUTED} 与 {@code PAUSED} 严格正交：闭麦仅影响麦克风采集态（{@link AgentUiActivity#MUTED}），
 * 绝不塌缩为逻辑暂停态 {@link BotVisualState#PAUSED}。
 */
public final class BotPresentationMapper {

    private BotPresentationMapper() {
    }

    /** 将内核会话事实投影为 GGEC Bot 8 态表现模型。 */
    @NonNull
    public static BotVisualState projectBotVisualState(@Nullable AgentSessionSnapshot s) {
        if (s == null) {
            return BotVisualState.SLEEPING;
        }
        // 1. ERROR 最高优先级（仅致命会话级错误；存活连接中的 TURN_REJECTED 绝不触发全局断线态）
        if (isFatalSessionError(s)) {
            return BotVisualState.ERROR;
        }
        // 2. CONNECTING / RECONNECTING
        if (s.transportState() == TransportState.CONNECTING
                || s.transportState() == TransportState.RECONNECTING) {
            return BotVisualState.CONNECTING;
        }
        // 3. PAUSED（仅由逻辑会话暂停态驱动，绝不与 MUTED 混淆）
        if (s.sessionPhase() == SessionPhase.PAUSED) {
            return BotVisualState.PAUSED;
        }
        if (s.sessionPhase() == SessionPhase.STANDBY
                || s.transportState() == TransportState.DISCONNECTED) {
            return BotVisualState.SLEEPING;
        }
        // 4. SPEAKING
        if (s.turnState() == AgentTurnState.SPEAKING) {
            return BotVisualState.SPEAKING;
        }
        // 5. THINKING
        if (s.turnState() == AgentTurnState.THINKING) {
            return BotVisualState.THINKING;
        }
        // 6. LISTENING（含 HOLDING 与直接对话态）
        if (s.audioGate() == AudioGateState.HOLDING || s.userSpeaking()) {
            return BotVisualState.LISTENING;
        }
        // 7. OBSERVING（主动陪伴 / 触摸触发静默守候态，即使 MUTED 仍保持观察语义而不塌缩为 PAUSED）
        if (s.mode() == RealtimeSessionMode.AMBIENT_COMPANION
                || s.mode() == RealtimeSessionMode.TOUCH_TO_TALK) {
            return BotVisualState.OBSERVING;
        }
        return BotVisualState.LISTENING;
    }

    /** 将内核会话事实投影为细粒度 UI 活动态，严格保持与 {@link #projectBotVisualState} 相同优先级。 */
    @NonNull
    public static AgentUiActivity projectUiActivity(@Nullable AgentSessionSnapshot s) {
        if (s == null) {
            return AgentUiActivity.IDLE;
        }
        // 1. ERROR
        if (isFatalSessionError(s)) {
            return AgentUiActivity.ERROR;
        }
        // 2. CONNECTING / RECONNECTING
        if (s.transportState() == TransportState.CONNECTING) {
            return AgentUiActivity.CONNECTING;
        }
        if (s.transportState() == TransportState.RECONNECTING) {
            return AgentUiActivity.SUSPENDED;
        }
        // 3. PAUSED
        if (s.sessionPhase() == SessionPhase.PAUSED) {
            return AgentUiActivity.PAUSED;
        }
        if (s.sessionPhase() == SessionPhase.STANDBY
                || s.transportState() == TransportState.DISCONNECTED) {
            return AgentUiActivity.ENDED;
        }
        // 4. SPEAKING
        if (s.turnState() == AgentTurnState.SPEAKING) {
            return AgentUiActivity.SPEAKING;
        }
        // 5. THINKING
        if (s.turnState() == AgentTurnState.THINKING) {
            return AgentUiActivity.THINKING;
        }
        // 6. LISTENING（含 HOLDING）
        if (s.audioGate() == AudioGateState.HOLDING || s.userSpeaking()) {
            return AgentUiActivity.LISTENING;
        }
        // 闭麦态与 PAUSED 严格正交：仅在此处如实暴露细粒度 MUTED 徽标。
        if (s.audioGate() == AudioGateState.MUTED || s.muted()) {
            return AgentUiActivity.MUTED;
        }
        // 7. OBSERVING / READY
        if ((s.mode() == RealtimeSessionMode.SINGLE_TURN_QA
                || s.mode() == RealtimeSessionMode.TOUCH_TO_TALK)
                && s.audioGate() == AudioGateState.GATED) {
            return AgentUiActivity.CONNECTED_READY;
        }
        if (s.mode() == RealtimeSessionMode.AMBIENT_COMPANION) {
            return AgentUiActivity.SILENT_LISTENING;
        }
        return AgentUiActivity.LISTENING;
    }

    private static boolean isFatalSessionError(@NonNull AgentSessionSnapshot s) {
        AgentError error = s.error();
        if (error == null) {
            return false;
        }
        return !(s.isRunning() && s.isConnected() && error.kind() == AgentError.Kind.TURN_REJECTED);
    }

    @NonNull
    public static AgentUiActivity projectStandbyActivity(@NonNull WakeupStandbyStatus status) {
        return switch (status) {
            case DORMANT -> AgentUiActivity.IDLE;
            case ARMED -> AgentUiActivity.STANDBY;
            case VERIFYING -> AgentUiActivity.WAKING;
        };
    }
}
