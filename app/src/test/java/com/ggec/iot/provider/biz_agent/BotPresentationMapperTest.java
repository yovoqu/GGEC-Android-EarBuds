package com.ggec.iot.provider.biz_agent;

import static org.junit.Assert.assertEquals;

import com.ggec.iot.domain.ai.agent.AgentUiActivity;
import com.ggec.iot.domain.ai.bot.BotVisualState;
import com.yovo.biz_agent.model.agent.AgentArchetype;
import com.yovo.biz_agent.model.media.MediaPerceptionSnapshot;
import com.yovo.biz_agent.model.session.AgentTurnPolicy;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.AgentTurnState;
import com.yovo.biz_agent.model.session.AudioGateState;
import com.yovo.biz_agent.model.session.ExecutionChannel;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.session.SessionActivitySnapshot;
import com.yovo.biz_agent.model.session.SessionPhase;
import com.yovo.biz_agent.model.session.TransportState;
import com.yovo.biz_agent.model.wakeup.WakeupStandbyStatus;

import org.junit.Test;

import java.util.List;

/** 验证严格优先级与正交性：ERROR > CONNECTING/RECONNECTING > PAUSED > SPEAKING > THINKING > LISTENING > OBSERVING > SLEEPING。 */
public final class BotPresentationMapperTest {

    @Test
    public void projectsPureKernelFactsWithStrictPriorityAndOrthogonalMute() {
        assertEquals(BotVisualState.SLEEPING, BotPresentationMapper.projectBotVisualState(null));

        // 1. ERROR 始终高于 CONNECTING/PAUSED/SPEAKING
        AgentSessionSnapshot errDuringConnecting = snapshot(
                RealtimeSessionMode.INTERACTIVE_CALL, SessionPhase.RUNNING, TransportState.CONNECTING,
                AgentTurnState.SPEAKING, AudioGateState.OPEN, false, false,
                AgentError.of(AgentError.Kind.AUTH_INVALID, "401"));
        assertEquals(BotVisualState.ERROR, BotPresentationMapper.projectBotVisualState(errDuringConnecting));
        assertEquals(AgentUiActivity.ERROR, BotPresentationMapper.projectUiActivity(errDuringConnecting));

        // 1b. 存活连接中的 TURN_REJECTED 不得塌缩为 ERROR（避免 UI 误报“通话已断开”）
        AgentSessionSnapshot turnRejectedWhileLive = snapshot(
                RealtimeSessionMode.TOUCH_TO_TALK, SessionPhase.RUNNING, TransportState.CONNECTED,
                AgentTurnState.IDLE, AudioGateState.GATED, false, false,
                AgentError.of(AgentError.Kind.TURN_REJECTED, "append image before audio"));
        assertEquals(BotVisualState.OBSERVING, BotPresentationMapper.projectBotVisualState(turnRejectedWhileLive));
        assertEquals(AgentUiActivity.CONNECTED_READY, BotPresentationMapper.projectUiActivity(turnRejectedWhileLive));

        // 2. CONNECTING / RECONNECTING 高于 PAUSED 与 HOLDING
        AgentSessionSnapshot connectingWhilePaused = snapshot(
                RealtimeSessionMode.AMBIENT_COMPANION, SessionPhase.PAUSED, TransportState.RECONNECTING,
                AgentTurnState.IDLE, AudioGateState.HOLDING, false, false, null);
        assertEquals(BotVisualState.CONNECTING, BotPresentationMapper.projectBotVisualState(connectingWhilePaused));
        assertEquals(AgentUiActivity.SUSPENDED, BotPresentationMapper.projectUiActivity(connectingWhilePaused));

        // 3. PAUSED 高于 SPEAKING / HOLDING
        AgentSessionSnapshot pausedSpeaking = snapshot(
                RealtimeSessionMode.AMBIENT_COMPANION, SessionPhase.PAUSED, TransportState.CONNECTED,
                AgentTurnState.SPEAKING, AudioGateState.HOLDING, false, false, null);
        assertEquals(BotVisualState.PAUSED, BotPresentationMapper.projectBotVisualState(pausedSpeaking));
        assertEquals(AgentUiActivity.PAUSED, BotPresentationMapper.projectUiActivity(pausedSpeaking));

        // 4. SPEAKING 高于 THINKING / HOLDING / MUTED
        AgentSessionSnapshot speakingMuted = snapshot(
                RealtimeSessionMode.AMBIENT_COMPANION, SessionPhase.RUNNING, TransportState.CONNECTED,
                AgentTurnState.SPEAKING, AudioGateState.MUTED, true, false, null);
        assertEquals(BotVisualState.SPEAKING, BotPresentationMapper.projectBotVisualState(speakingMuted));
        assertEquals(AgentUiActivity.SPEAKING, BotPresentationMapper.projectUiActivity(speakingMuted));

        // 5. THINKING
        AgentSessionSnapshot thinking = snapshot(
                RealtimeSessionMode.AMBIENT_COMPANION, SessionPhase.RUNNING, TransportState.CONNECTED,
                AgentTurnState.THINKING, AudioGateState.GATED, false, false, null);
        assertEquals(BotVisualState.THINKING, BotPresentationMapper.projectBotVisualState(thinking));

        // 6. HOLDING -> LISTENING（即使 muted=true，显式聆听仍高于 MUTED）
        AgentSessionSnapshot holding = snapshot(
                RealtimeSessionMode.AMBIENT_COMPANION, SessionPhase.RUNNING, TransportState.CONNECTED,
                AgentTurnState.IDLE, AudioGateState.HOLDING, true, true, null);
        assertEquals(BotVisualState.LISTENING, BotPresentationMapper.projectBotVisualState(holding));
        assertEquals(AgentUiActivity.LISTENING, BotPresentationMapper.projectUiActivity(holding));

        // 7. MUTED 与 PAUSED 严格正交：主动陪伴闭麦仍为 OBSERVING，UI 活动态暴露 MUTED
        AgentSessionSnapshot ambientMuted = snapshot(
                RealtimeSessionMode.AMBIENT_COMPANION, SessionPhase.RUNNING, TransportState.CONNECTED,
                AgentTurnState.IDLE, AudioGateState.MUTED, true, false, null);
        assertEquals(BotVisualState.OBSERVING, BotPresentationMapper.projectBotVisualState(ambientMuted));
        assertEquals(AgentUiActivity.MUTED, BotPresentationMapper.projectUiActivity(ambientMuted));

        // 8. 主动陪伴稳态 -> OBSERVING (UI: SILENT_LISTENING)
        AgentSessionSnapshot observing = snapshot(
                RealtimeSessionMode.AMBIENT_COMPANION, SessionPhase.RUNNING, TransportState.CONNECTED,
                AgentTurnState.IDLE, AudioGateState.OPEN, false, false, null);
        assertEquals(BotVisualState.OBSERVING, BotPresentationMapper.projectBotVisualState(observing));
        assertEquals(AgentUiActivity.SILENT_LISTENING, BotPresentationMapper.projectUiActivity(observing));

        // 9. 直接对话闭麦仍为 LISTENING（不塌缩为 PAUSED），UI 活动态为 MUTED
        AgentSessionSnapshot callMuted = snapshot(
                RealtimeSessionMode.INTERACTIVE_CALL, SessionPhase.RUNNING, TransportState.CONNECTED,
                AgentTurnState.IDLE, AudioGateState.MUTED, true, false, null);
        assertEquals(BotVisualState.LISTENING, BotPresentationMapper.projectBotVisualState(callMuted));
        assertEquals(AgentUiActivity.MUTED, BotPresentationMapper.projectUiActivity(callMuted));

        // 10. 离线待命态投影
        assertEquals(AgentUiActivity.IDLE, BotPresentationMapper.projectStandbyActivity(WakeupStandbyStatus.DORMANT));
        assertEquals(AgentUiActivity.STANDBY, BotPresentationMapper.projectStandbyActivity(WakeupStandbyStatus.ARMED));
        assertEquals(AgentUiActivity.WAKING, BotPresentationMapper.projectStandbyActivity(WakeupStandbyStatus.VERIFYING));
    }

    private static AgentSessionSnapshot snapshot(
            RealtimeSessionMode mode,
            SessionPhase phase,
            TransportState transport,
            AgentTurnState turn,
            AudioGateState gate,
            boolean muted,
            boolean userSpeaking,
            AgentError error) {
        return new AgentSessionSnapshot(
                "rt_1", "agent.companion", AgentArchetype.REALTIME_STREAM, ExecutionChannel.AUDIO_REALTIME,
                mode, phase, transport, turn, gate,
                "TestModel", null, AgentTurnPolicy.BARGE_IN, muted,
                MediaPerceptionSnapshot.EMPTY, userSpeaking, 0f,
                null, null, List.of(), null, error, 100L, 200L, SessionActivitySnapshot.IDLE, null);
    }
}
