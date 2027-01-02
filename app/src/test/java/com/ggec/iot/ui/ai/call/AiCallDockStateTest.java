package com.ggec.iot.ui.ai.call;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.model.AiAudioInputSource;
import com.ggec.iot.domain.ai.port.AiAudioRoute;
import com.ggec.iot.domain.ai.port.AiAudioRouteSnapshot;
import com.ggec.iot.domain.ai.voice.VoiceTurnPolicy;

import org.junit.Test;

public final class AiCallDockStateTest {

    @Test
    public void projectsIdlePhoneSpeakerCaptionsAndBargeInIntoCompactDockSlots() {
        AiCallUiState idle = AiCallUiState.idle(VoiceTurnPolicy.BARGE_IN);
        AiCallDockState dock = AiCallDockState.from(idle);

        assertEquals(R.drawable.ic_ai_call_mic, dock.mic().iconRes());
        assertEquals(AiCallDockState.Tone.NEUTRAL, dock.mic().tone());
        assertEquals(R.string.ai_call_input_phone_mic, dock.mic().contentDescRes());

        assertEquals(R.drawable.ic_ai_call_speaker, dock.output().iconRes());
        assertEquals(AiCallDockState.Tone.ACTIVE, dock.output().tone());
        assertEquals(R.string.ai_call_speaker_label, dock.output().contentDescRes());

        assertEquals(R.drawable.ic_ai_call_subtitles, dock.captions().iconRes());
        assertEquals(AiCallDockState.Tone.ACTIVE, dock.captions().tone());
        assertEquals(R.string.ai_call_subtitles_on, dock.captions().contentDescRes());

        assertEquals(R.drawable.ic_ai_call_barge_in, dock.turnPolicy().iconRes());
        assertEquals(AiCallDockState.Tone.ACTIVE, dock.turnPolicy().tone());
        assertEquals(R.string.ai_call_turn_policy_toggle_desc, dock.turnPolicy().contentDescRes());
        assertEquals(R.string.ai_call_turn_barge_in, dock.turnPolicy().contentDescArgRes());

        assertFalse(dock.primaryAction().live());
        assertEquals(R.drawable.ic_ai_call_start, dock.primaryAction().iconRes());
        assertEquals(R.string.ai_call_start, dock.primaryAction().contentDescRes());
    }

    @Test
    public void projectsMutedInputsOutputsAndTurnByTurnCorrectly() {
        AiCallUiState liveMuted = AiCallUiState.idle(VoiceTurnPolicy.TURN_BY_TURN)
                .withPhase(AiCallUiState.Phase.LISTENING, R.string.ai_call_phase_listening)
                .withMicMuted(true)
                .withAudioRoute(new AiAudioRouteSnapshot(AiAudioRoute.MUTED, true, "EarBuds"))
                .withCaptionsVisible(false);

        AiCallDockState dock = AiCallDockState.from(liveMuted);

        assertEquals(R.drawable.ic_ai_call_mic_off, dock.mic().iconRes());
        assertEquals(AiCallDockState.Tone.WARNING, dock.mic().tone());
        assertEquals(R.string.ai_call_unmute, dock.mic().contentDescRes());

        assertEquals(R.drawable.ic_ai_call_speaker_off, dock.output().iconRes());
        assertEquals(AiCallDockState.Tone.WARNING, dock.output().tone());
        assertEquals(R.string.ai_call_output_muted_label, dock.output().contentDescRes());

        assertEquals(R.drawable.ic_ai_call_subtitles, dock.captions().iconRes());
        assertEquals(AiCallDockState.Tone.NEUTRAL, dock.captions().tone());
        assertEquals(R.string.ai_call_subtitles_off, dock.captions().contentDescRes());

        assertEquals(R.drawable.ic_ai_call_turn_by_turn, dock.turnPolicy().iconRes());
        assertEquals(AiCallDockState.Tone.NEUTRAL, dock.turnPolicy().tone());
        assertEquals(R.string.ai_call_turn_by_turn, dock.turnPolicy().contentDescArgRes());

        assertTrue(dock.primaryAction().live());
        assertEquals(R.drawable.ic_ai_call_hangup, dock.primaryAction().iconRes());
        assertEquals(R.string.ai_call_hang_up, dock.primaryAction().contentDescRes());
    }

    @Test
    public void projectsBluetoothInputAndEarpieceOrBluetoothOutputCorrectly() {
        AiCallUiState btState = AiCallUiState.idle()
                .withPrivateStreamCapable(true)
                .withInputSource(AiAudioInputSource.BLUETOOTH_DEVICE)
                .withAudioRoute(new AiAudioRouteSnapshot(AiAudioRoute.BLUETOOTH, true, "GGEC Buds"));
        AiCallDockState btDock = AiCallDockState.from(btState);

        assertEquals(R.drawable.ic_ai_call_bluetooth, btDock.mic().iconRes());
        assertEquals(AiCallDockState.Tone.ACTIVE, btDock.mic().tone());
        assertEquals(R.drawable.ic_ai_call_bluetooth, btDock.output().iconRes());
        assertEquals(AiCallDockState.Tone.ACTIVE, btDock.output().tone());

        AiCallUiState earpieceState = btState
                .withAudioRoute(new AiAudioRouteSnapshot(AiAudioRoute.EARPIECE, false, null));
        AiCallDockState earpieceDock = AiCallDockState.from(earpieceState);

        assertEquals(R.drawable.ic_ai_call_earpiece, earpieceDock.output().iconRes());
        assertEquals(AiCallDockState.Tone.NEUTRAL, earpieceDock.output().tone());
        assertEquals(R.string.ai_call_earpiece_label, earpieceDock.output().contentDescRes());
    }
}
