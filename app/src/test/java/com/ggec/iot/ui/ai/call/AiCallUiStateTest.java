package com.ggec.iot.ui.ai.call;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.agent.AgentRealtimeView;
import com.ggec.iot.domain.ai.agent.AgentUiActivity;
import com.ggec.iot.domain.ai.model.AiAudioInputSource;
import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.port.AiAudioRouteSnapshot;
import com.ggec.iot.domain.ai.voice.VoiceDuplex;

import org.junit.Test;

import java.util.List;

public final class AiCallUiStateTest {

    @Test
    public void mapsActiveSpeakingRealtimeViewToInterruptibleSpeakingPhase() {
        AgentRealtimeView rt = new AgentRealtimeView(
                "s1", "voice_dialog", AgentUiActivity.SPEAKING, true, "gpt-realtime",
                VoiceDuplex.FULL_DUPLEX, false, false, false, false,
                0.4f, null, "Hello", List.of(), null, null, 1000L);

        AiCallUiState ui = AiCallUiState.fromRealtime(
                rt, AiAudioRouteSnapshot.speaker(), true, AiAudioInputSource.BLUETOOTH_DEVICE);

        assertEquals(AiCallUiState.Phase.SPEAKING, ui.phase());
        assertTrue(ui.live());
        assertTrue(ui.interruptible());
        assertFalse(ui.micMuted());
        assertEquals(AiAudioInputSource.BLUETOOTH_DEVICE, ui.inputSource());
    }

    @Test
    public void mapsAuthErrorToSettingsActionAndRetryableErrorToRetryAction() {
        AgentRealtimeView authErr = new AgentRealtimeView(
                "s1", "agent.yobot", AgentUiActivity.ERROR, false, null,
                VoiceDuplex.FULL_DUPLEX, false, false, false, false,
                0f, null, null, List.of(), AiFailureKind.VOICE_NOT_CONFIGURED, "missing key", 1000L);
        AiCallUiState uiAuth = AiCallUiState.fromRealtime(
                authErr, AiAudioRouteSnapshot.speaker(), false, AiAudioInputSource.PHONE_MIC);
        assertEquals(AiCallUiState.Phase.ERROR, uiAuth.phase());
        assertEquals(AiCallUiState.Action.SETTINGS, uiAuth.action());

        AgentRealtimeView netErr = new AgentRealtimeView(
                "s1", "agent.yobot", AgentUiActivity.ERROR, false, null,
                VoiceDuplex.FULL_DUPLEX, false, false, false, false,
                0f, null, null, List.of(), AiFailureKind.NETWORK, "offline", 1000L);
        AiCallUiState uiNet = AiCallUiState.fromRealtime(
                netErr, AiAudioRouteSnapshot.speaker(), false, AiAudioInputSource.PHONE_MIC);
        assertEquals(AiCallUiState.Phase.ERROR, uiNet.phase());
        assertEquals(AiCallUiState.Action.RETRY, uiNet.action());

        AiCallUiState normalEnded = uiNet.withNormalEnded(AiAudioRouteSnapshot.speaker());
        assertEquals(AiCallUiState.Phase.ENDED, normalEnded.phase());
        assertEquals(AiCallUiState.Action.NONE, normalEnded.action());
        assertEquals(null, normalEnded.reason());
        assertFalse(normalEnded.live());
        assertTrue(normalEnded.ended());
    }

    @Test
    public void mapsConnectedReadyOfflineStandbyAndInstantListeningCleanly() {
        AgentRealtimeView connectedReady = new AgentRealtimeView(
                "s1", "agent.yobot", AgentUiActivity.CONNECTED_READY, true, "qwen3.8-omni-flash-realtime",
                VoiceDuplex.HALF_DUPLEX, false, false, false, false,
                0f, null, null, List.of(), null, null, 1000L);
        AiCallUiState uiReady = AiCallUiState.fromRealtime(
                connectedReady, AiAudioRouteSnapshot.speaker(), false, AiAudioInputSource.PHONE_MIC);
        assertEquals(AiCallUiState.Phase.CONNECTED_READY, uiReady.phase());
        assertEquals(R.string.ai_call_phase_connected_ready, uiReady.title());
        assertTrue(uiReady.live());
        assertTrue(uiReady.cloudConnected());

        AgentRealtimeView offlineStandby = new AgentRealtimeView(
                "s1", "agent.yobot", AgentUiActivity.STANDBY, false, "qwen3.8-omni-flash-realtime",
                VoiceDuplex.HALF_DUPLEX, false, false, false, false,
                0f, null, null, List.of(), null, null, 1000L);
        AiCallUiState uiStandby = AiCallUiState.fromRealtime(
                offlineStandby, AiAudioRouteSnapshot.speaker(), false, AiAudioInputSource.PHONE_MIC);
        assertEquals(AiCallUiState.Phase.STANDBY, uiStandby.phase());
        assertEquals(R.string.ai_call_phase_standby, uiStandby.title());
        assertFalse(uiStandby.live());
        assertFalse(uiStandby.cloudConnected());

        // 物理 VAD 或按住触发即时消息时，标题必须统一为「正在聆听」而非「正在录音」
        AgentRealtimeView instantListening = new AgentRealtimeView(
                "s1", "agent.yobot", AgentUiActivity.LISTENING, true, "qwen3.8-omni-flash-realtime",
                VoiceDuplex.HALF_DUPLEX, false, false, true, false,
                0.5f, null, null, List.of(), null, null, 1000L);
        AiCallUiState uiListening = AiCallUiState.fromRealtime(
                instantListening, AiAudioRouteSnapshot.speaker(), false, AiAudioInputSource.PHONE_MIC);
        assertEquals(AiCallUiState.Phase.LISTENING, uiListening.phase());
        assertEquals(R.string.ai_call_phase_listening, uiListening.title());
        assertTrue(uiListening.live());
        assertTrue(uiListening.explicitTurnActive());

        // 暂停态与工具执行态标题映射验证
        AgentRealtimeView pausedView = new AgentRealtimeView(
                "s1", "agent.yobot", com.ggec.iot.domain.ai.agent.AgentRealtimeMode.AMBIENT_COMPANION,
                AgentUiActivity.PAUSED, com.ggec.iot.domain.ai.bot.BotVisualState.PAUSED,
                true, false, true, "gpt-realtime", null, VoiceDuplex.FULL_DUPLEX,
                false, false, false, true, 0f, null, null, List.of(), null, null, 1000L, null);
        AiCallUiState uiPaused = AiCallUiState.fromRealtime(
                pausedView, AiAudioRouteSnapshot.speaker(), false, AiAudioInputSource.PHONE_MIC);
        assertEquals(AiCallUiState.Phase.PAUSED, uiPaused.phase());
        assertEquals(R.string.ai_call_phase_paused, uiPaused.title());
        assertTrue(uiPaused.live());

        AgentRealtimeView photoToolView = new AgentRealtimeView(
                "s1", "agent.yobot", com.ggec.iot.domain.ai.agent.AgentRealtimeMode.AMBIENT_COMPANION,
                AgentUiActivity.THINKING, com.ggec.iot.domain.ai.bot.BotVisualState.THINKING,
                true, true, false, "gpt-realtime", null, VoiceDuplex.FULL_DUPLEX,
                false, true, false, true, 0f, null, null, List.of(), null, null, 1000L, "take_photo");
        AiCallUiState uiPhotoTool = AiCallUiState.fromRealtime(
                photoToolView, AiAudioRouteSnapshot.speaker(), true, AiAudioInputSource.BLUETOOTH_DEVICE);
        assertEquals(AiCallUiState.Phase.THINKING, uiPhotoTool.phase());
        assertEquals(R.string.ai_call_phase_tool_photo, uiPhotoTool.title());
    }
}
