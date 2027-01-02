package com.ggec.iot.ui.ai.call;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.agent.AgentActiveToolView;
import com.ggec.iot.domain.ai.agent.AgentActivityStage;
import com.ggec.iot.domain.ai.agent.AgentActivityView;
import com.ggec.iot.domain.ai.agent.AgentRealtimeMode;
import com.ggec.iot.domain.ai.agent.AgentRealtimeView;
import com.ggec.iot.domain.ai.agent.AgentToolCategory;
import com.ggec.iot.domain.ai.agent.AgentUiActivity;
import com.ggec.iot.domain.ai.bot.BotVisualState;
import com.ggec.iot.domain.ai.model.AiAudioInputSource;
import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.port.AiAudioRouteSnapshot;
import com.ggec.iot.domain.ai.voice.VoiceTurnPolicy;

import org.junit.Test;

import java.util.List;

public final class AiCallUiStateTest {

    @Test
    public void mapsActiveSpeakingRealtimeViewToInterruptibleSpeakingPhase() {
        AgentRealtimeView rt = new AgentRealtimeView(
                "s1", "agent.companion", AgentRealtimeMode.INTERACTIVE_CALL,
                AgentUiActivity.SPEAKING, BotVisualState.SPEAKING,
                true, true, false, "gpt-realtime", null,
                VoiceTurnPolicy.BARGE_IN, false, false, false, false,
                0.4f, null, "Hello", List.of(), null, null, 1000L, null);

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
                "s1", "agent.companion", AgentRealtimeMode.INTERACTIVE_CALL,
                AgentUiActivity.ERROR, BotVisualState.ERROR,
                false, false, false, null, null,
                VoiceTurnPolicy.BARGE_IN, false, false, false, false,
                0f, null, null, List.of(), AiFailureKind.VOICE_NOT_CONFIGURED, null, 1000L, null);
        AiCallUiState uiAuth = AiCallUiState.fromRealtime(
                authErr, AiAudioRouteSnapshot.speaker(), false, AiAudioInputSource.PHONE_MIC);
        assertEquals(AiCallUiState.Phase.ERROR, uiAuth.phase());
        assertEquals(AiCallUiState.Action.SETTINGS, uiAuth.action());

        AgentRealtimeView netErr = new AgentRealtimeView(
                "s1", "agent.companion", AgentRealtimeMode.INTERACTIVE_CALL,
                AgentUiActivity.ERROR, BotVisualState.ERROR,
                false, false, false, null, null,
                VoiceTurnPolicy.BARGE_IN, false, false, false, false,
                0f, null, null, List.of(), AiFailureKind.NETWORK, null, 1000L, null);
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
                "s1", "agent.companion", AgentRealtimeMode.TOUCH_TO_TALK,
                AgentUiActivity.CONNECTED_READY, BotVisualState.OBSERVING,
                true, true, false, "qwen3.8-omni-flash-realtime", null,
                VoiceTurnPolicy.TURN_BY_TURN, false, false, false, false,
                0f, null, null, List.of(), null, null, 1000L, null);
        AiCallUiState uiReady = AiCallUiState.fromRealtime(
                connectedReady, AiAudioRouteSnapshot.speaker(), false, AiAudioInputSource.PHONE_MIC);
        assertEquals(AiCallUiState.Phase.CONNECTED_READY, uiReady.phase());
        assertEquals(R.string.ai_call_phase_connected_ready, uiReady.title());
        assertTrue(uiReady.live());
        assertTrue(uiReady.cloudConnected());

        AgentRealtimeView offlineStandby = new AgentRealtimeView(
                "s1", "agent.companion", AgentRealtimeMode.SINGLE_TURN_QA,
                AgentUiActivity.STANDBY, BotVisualState.SLEEPING,
                false, false, false, "qwen3.8-omni-flash-realtime", null,
                VoiceTurnPolicy.TURN_BY_TURN, false, false, false, false,
                0f, null, null, List.of(), null, null, 1000L, null);
        AiCallUiState uiStandby = AiCallUiState.fromRealtime(
                offlineStandby, AiAudioRouteSnapshot.speaker(), false, AiAudioInputSource.PHONE_MIC);
        assertEquals(AiCallUiState.Phase.STANDBY, uiStandby.phase());
        assertEquals(R.string.ai_call_phase_standby, uiStandby.title());
        assertFalse(uiStandby.live());
        assertFalse(uiStandby.cloudConnected());

        AgentRealtimeView instantListening = new AgentRealtimeView(
                "s1", "agent.companion", AgentRealtimeMode.TOUCH_TO_TALK,
                AgentUiActivity.LISTENING, BotVisualState.LISTENING,
                true, true, false, "qwen3.8-omni-flash-realtime", null,
                VoiceTurnPolicy.TURN_BY_TURN, false, false, true, false,
                0.5f, null, null, List.of(), null, null, 1000L, null);
        AiCallUiState uiListening = AiCallUiState.fromRealtime(
                instantListening, AiAudioRouteSnapshot.speaker(), false, AiAudioInputSource.PHONE_MIC);
        assertEquals(AiCallUiState.Phase.LISTENING, uiListening.phase());
        assertEquals(R.string.ai_call_phase_listening, uiListening.title());
        assertTrue(uiListening.live());
        assertTrue(uiListening.explicitTurnActive());

        AgentRealtimeView pausedView = new AgentRealtimeView(
                "s1", "agent.companion", AgentRealtimeMode.AMBIENT_COMPANION,
                AgentUiActivity.PAUSED, BotVisualState.PAUSED,
                true, false, true, "gpt-realtime", null, VoiceTurnPolicy.BARGE_IN,
                false, false, false, true, 0f, null, null, List.of(), null, null, 1000L, null);
        AiCallUiState uiPaused = AiCallUiState.fromRealtime(
                pausedView, AiAudioRouteSnapshot.speaker(), false, AiAudioInputSource.PHONE_MIC);
        assertEquals(AiCallUiState.Phase.PAUSED, uiPaused.phase());
        assertEquals(R.string.ai_call_phase_paused, uiPaused.title());
        assertTrue(uiPaused.live());

        AgentActivityView photoActivity = new AgentActivityView(
                AgentActivityStage.EXECUTING_TOOL,
                List.of(new AgentActiveToolView(
                        "call_1", "custom_cam_action", AgentToolCategory.MEDIA_PERCEPTION,
                        true, false, false, null, 1000L)),
                false, null, null, null);
        AgentRealtimeView photoToolView = new AgentRealtimeView(
                "s1", "agent.companion", AgentRealtimeMode.AMBIENT_COMPANION,
                AgentUiActivity.THINKING, BotVisualState.THINKING,
                true, true, false, "gpt-realtime", null, VoiceTurnPolicy.BARGE_IN,
                false, true, false, true, 0f, null, null, List.of(), null, null, 1000L,
                "custom_cam_action", photoActivity);
        AiCallUiState uiPhotoTool = AiCallUiState.fromRealtime(
                photoToolView, AiAudioRouteSnapshot.speaker(), true, AiAudioInputSource.BLUETOOTH_DEVICE);
        assertEquals(AiCallUiState.Phase.THINKING, uiPhotoTool.phase());
        assertEquals(R.string.ai_call_phase_tool_photo, uiPhotoTool.title());

        AgentActivityView memoryActivity = new AgentActivityView(
                AgentActivityStage.EXECUTING_TOOL,
                List.of(new AgentActiveToolView(
                        "call_2", "recall_facts", AgentToolCategory.COGNITION_MEMORY,
                        true, false, false, null, 1000L)),
                false, null, null, null);
        assertEquals(R.string.ai_call_phase_tool_memory, AiCallUiState.titleResForActivity(memoryActivity));

        AgentActivityView uploadActivity = new AgentActivityView(
                AgentActivityStage.UPLOADING_MEDIA, List.of(), true, null, null, null);
        assertEquals(R.string.ai_call_phase_uploading_media, AiCallUiState.titleResForActivity(uploadActivity));

        AgentActivityView approvalActivity = new AgentActivityView(
                AgentActivityStage.AWAITING_APPROVAL, List.of(), false, null, null, null);
        assertEquals(R.string.ai_call_phase_awaiting_approval, AiCallUiState.titleResForActivity(approvalActivity));
    }

    @Test
    public void enforcesCanonicalPrecedenceErrorOverReconnectingOverPausedOverListeningOverMuted() {
        // ERROR 高于 PAUSED 与 MUTED
        AgentRealtimeView errorWhilePaused = new AgentRealtimeView(
                "s1", "agent.companion", AgentRealtimeMode.INTERACTIVE_CALL,
                AgentUiActivity.ERROR, BotVisualState.ERROR,
                false, false, true, "gpt-realtime", null,
                VoiceTurnPolicy.BARGE_IN, true, false, false, false,
                0f, null, null, List.of(), AiFailureKind.NETWORK, null, 1000L, null);
        AiCallUiState uiError = AiCallUiState.fromRealtime(
                errorWhilePaused, AiAudioRouteSnapshot.speaker(), false, AiAudioInputSource.PHONE_MIC);
        assertEquals(AiCallUiState.Phase.ERROR, uiError.phase());
        assertEquals(R.string.ai_call_phase_failed, uiError.title());

        // RECONNECTING (SUSPENDED) 高于 PAUSED 与 MUTED
        AgentRealtimeView reconnectingWhilePaused = new AgentRealtimeView(
                "s1", "agent.companion", AgentRealtimeMode.AMBIENT_COMPANION,
                AgentUiActivity.SUSPENDED, BotVisualState.CONNECTING,
                true, false, true, "gpt-realtime", null,
                VoiceTurnPolicy.BARGE_IN, true, false, false, true,
                0f, null, null, List.of(), null, null, 1000L, null);
        AiCallUiState uiReconnecting = AiCallUiState.fromRealtime(
                reconnectingWhilePaused, AiAudioRouteSnapshot.speaker(), false, AiAudioInputSource.PHONE_MIC);
        assertEquals(AiCallUiState.Phase.RECONNECTING, uiReconnecting.phase());
        assertEquals(R.string.ai_call_phase_reconnecting, uiReconnecting.title());

        // PAUSED 高于 MUTED
        AgentRealtimeView pausedAndMuted = new AgentRealtimeView(
                "s1", "agent.companion", AgentRealtimeMode.AMBIENT_COMPANION,
                AgentUiActivity.PAUSED, BotVisualState.PAUSED,
                true, true, true, "gpt-realtime", null,
                VoiceTurnPolicy.BARGE_IN, true, false, false, true,
                0f, null, null, List.of(), null, null, 1000L, null);
        AiCallUiState uiPaused = AiCallUiState.fromRealtime(
                pausedAndMuted, AiAudioRouteSnapshot.speaker(), false, AiAudioInputSource.PHONE_MIC);
        assertEquals(AiCallUiState.Phase.PAUSED, uiPaused.phase());
        assertEquals(R.string.ai_call_phase_paused, uiPaused.title());

        // LISTENING 高于 MUTED
        AgentRealtimeView listeningAndMuted = new AgentRealtimeView(
                "s1", "agent.companion", AgentRealtimeMode.TOUCH_TO_TALK,
                AgentUiActivity.LISTENING, BotVisualState.LISTENING,
                true, true, false, "gpt-realtime", null,
                VoiceTurnPolicy.TURN_BY_TURN, true, false, true, false,
                0.5f, null, null, List.of(), null, null, 1000L, null);
        AiCallUiState uiListening = AiCallUiState.fromRealtime(
                listeningAndMuted, AiAudioRouteSnapshot.speaker(), false, AiAudioInputSource.PHONE_MIC);
        assertEquals(AiCallUiState.Phase.LISTENING, uiListening.phase());
        assertEquals(R.string.ai_call_phase_listening, uiListening.title());

        // MUTED 高于 OBSERVING (SILENT_LISTENING)
        AgentRealtimeView mutedObserving = new AgentRealtimeView(
                "s1", "agent.companion", AgentRealtimeMode.AMBIENT_COMPANION,
                AgentUiActivity.SILENT_LISTENING, BotVisualState.OBSERVING,
                true, true, false, "gpt-realtime", null,
                VoiceTurnPolicy.BARGE_IN, true, false, false, true,
                0f, null, null, List.of(), null, null, 1000L, null);
        AiCallUiState uiMuted = AiCallUiState.fromRealtime(
                mutedObserving, AiAudioRouteSnapshot.speaker(), false, AiAudioInputSource.PHONE_MIC);
        assertEquals(AiCallUiState.Phase.MUTED, uiMuted.phase());
        assertEquals(R.string.ai_call_phase_muted, uiMuted.title());
    }
}
