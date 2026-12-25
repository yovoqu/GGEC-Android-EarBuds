package com.ggec.iot.ui.ai.call;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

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
                "s1", "voice_dialog", AgentUiActivity.ERROR, false, null,
                VoiceDuplex.FULL_DUPLEX, false, false, false, false,
                0f, null, null, List.of(), AiFailureKind.VOICE_NOT_CONFIGURED, "missing key", 1000L);
        AiCallUiState uiAuth = AiCallUiState.fromRealtime(
                authErr, AiAudioRouteSnapshot.speaker(), false, AiAudioInputSource.PHONE_MIC);
        assertEquals(AiCallUiState.Phase.OFFLINE, uiAuth.phase());
        assertEquals(AiCallUiState.Action.SETTINGS, uiAuth.action());

        AgentRealtimeView netErr = new AgentRealtimeView(
                "s1", "voice_dialog", AgentUiActivity.ERROR, false, null,
                VoiceDuplex.FULL_DUPLEX, false, false, false, false,
                0f, null, null, List.of(), AiFailureKind.NETWORK, "offline", 1000L);
        AiCallUiState uiNet = AiCallUiState.fromRealtime(
                netErr, AiAudioRouteSnapshot.speaker(), false, AiAudioInputSource.PHONE_MIC);
        assertEquals(AiCallUiState.Action.RETRY, uiNet.action());
    }
}
