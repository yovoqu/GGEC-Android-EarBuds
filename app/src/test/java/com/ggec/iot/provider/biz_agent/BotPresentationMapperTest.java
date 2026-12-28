package com.ggec.iot.provider.biz_agent;

import static org.junit.Assert.assertEquals;

import com.ggec.iot.domain.ai.agent.AgentUiActivity;
import com.ggec.iot.domain.ai.bot.BotVisualState;
import com.yovo.biz_agent.model.agent.AgentArchetype;
import com.yovo.biz_agent.model.media.MediaPerceptionSnapshot;
import com.yovo.biz_agent.model.session.AgentDuplex;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.AgentTurnState;
import com.yovo.biz_agent.model.session.AudioGateState;
import com.yovo.biz_agent.model.session.ExecutionChannel;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.session.SessionPhase;
import com.yovo.biz_agent.model.session.TransportState;
import com.yovo.biz_agent.model.wakeup.WakeupStandbyStatus;

import org.junit.Test;

import java.util.List;

/** 验证防火墙边界单向投影：:biz_agent 纯内核事实 -> :app GGEC Bot 7 态表现模型。 */
public final class BotPresentationMapperTest {

    @Test
    public void projectsPureKernelFactsToDecoupledBotVisualStates() {
        assertEquals(BotVisualState.SLEEPING, BotPresentationMapper.projectBotVisualState(null));

        // 1. 建连与重连 -> CONNECTING
        AgentSessionSnapshot connecting = snapshot(
                RealtimeSessionMode.AMBIENT_COMPANION, SessionPhase.RUNNING, TransportState.CONNECTING,
                AgentTurnState.IDLE, AudioGateState.OPEN, false, false, null);
        assertEquals(BotVisualState.CONNECTING, BotPresentationMapper.projectBotVisualState(connecting));
        assertEquals(AgentUiActivity.CONNECTING, BotPresentationMapper.projectUiActivity(connecting));

        // 2. 主动陪伴稳态 -> OBSERVING (UI: SILENT_LISTENING)
        AgentSessionSnapshot observing = snapshot(
                RealtimeSessionMode.AMBIENT_COMPANION, SessionPhase.RUNNING, TransportState.CONNECTED,
                AgentTurnState.IDLE, AudioGateState.OPEN, false, false, null);
        assertEquals(BotVisualState.OBSERVING, BotPresentationMapper.projectBotVisualState(observing));
        assertEquals(AgentUiActivity.SILENT_LISTENING, BotPresentationMapper.projectUiActivity(observing));

        // 3. 主动陪伴下按住直问 (HOLDING) -> LISTENING
        AgentSessionSnapshot holding = snapshot(
                RealtimeSessionMode.AMBIENT_COMPANION, SessionPhase.RUNNING, TransportState.CONNECTED,
                AgentTurnState.IDLE, AudioGateState.HOLDING, false, true, null);
        assertEquals(BotVisualState.LISTENING, BotPresentationMapper.projectBotVisualState(holding));
        assertEquals(AgentUiActivity.LISTENING, BotPresentationMapper.projectUiActivity(holding));

        // 4. 直接对话稳态 -> LISTENING
        AgentSessionSnapshot dialogListening = snapshot(
                RealtimeSessionMode.INTERACTIVE_CALL, SessionPhase.RUNNING, TransportState.CONNECTED,
                AgentTurnState.IDLE, AudioGateState.OPEN, false, false, null);
        assertEquals(BotVisualState.LISTENING, BotPresentationMapper.projectBotVisualState(dialogListening));

        // 5. 思考 / 工具调用 -> THINKING
        AgentSessionSnapshot thinking = snapshot(
                RealtimeSessionMode.AMBIENT_COMPANION, SessionPhase.RUNNING, TransportState.CONNECTED,
                AgentTurnState.THINKING, AudioGateState.GATED, false, false, null);
        assertEquals(BotVisualState.THINKING, BotPresentationMapper.projectBotVisualState(thinking));

        // 6. 播报中即使静音麦克风，Bot 视觉仍保持 SPEAKING（Mute 与播报正交！）
        AgentSessionSnapshot speakingMuted = snapshot(
                RealtimeSessionMode.AMBIENT_COMPANION, SessionPhase.RUNNING, TransportState.CONNECTED,
                AgentTurnState.SPEAKING, AudioGateState.MUTED, true, false, null);
        assertEquals(BotVisualState.SPEAKING, BotPresentationMapper.projectBotVisualState(speakingMuted));

        // 7. 用户主动 Pause（即便底层物理通道已休眠 DISCONNECTED）-> PAUSED
        AgentSessionSnapshot pausedSleeping = snapshot(
                RealtimeSessionMode.AMBIENT_COMPANION, SessionPhase.PAUSED, TransportState.DISCONNECTED,
                AgentTurnState.IDLE, AudioGateState.MUTED, false, false, null);
        assertEquals(BotVisualState.PAUSED, BotPresentationMapper.projectBotVisualState(pausedSleeping));
        assertEquals(AgentUiActivity.PAUSED, BotPresentationMapper.projectUiActivity(pausedSleeping));

        // 8. 致命失败回 STANDBY + error -> ERROR
        AgentSessionSnapshot failed = snapshot(
                RealtimeSessionMode.INTERACTIVE_CALL, SessionPhase.STANDBY, TransportState.DISCONNECTED,
                AgentTurnState.IDLE, AudioGateState.MUTED, false, false,
                AgentError.of(AgentError.Kind.AUTH_INVALID, "401"));
        assertEquals(BotVisualState.ERROR, BotPresentationMapper.projectBotVisualState(failed));
        assertEquals(AgentUiActivity.ERROR, BotPresentationMapper.projectUiActivity(failed));

        // 9. 离线待命态投影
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
                "rt_1", "agent.yobot", AgentArchetype.REALTIME_STREAM, ExecutionChannel.AUDIO_REALTIME,
                mode, phase, transport, turn, gate,
                "TestModel", null, AgentDuplex.FULL_DUPLEX, muted,
                MediaPerceptionSnapshot.EMPTY, userSpeaking, 0f,
                null, null, List.of(), null, error, 100L, 200L, null, null);
    }
}
