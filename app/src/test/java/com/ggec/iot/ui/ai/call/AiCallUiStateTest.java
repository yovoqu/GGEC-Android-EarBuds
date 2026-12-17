package com.ggec.iot.ui.ai.call;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.model.AiFailure;
import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.port.AiAudioRoute;
import com.ggec.iot.domain.ai.port.AiAudioRouteSnapshot;
import com.ggec.iot.domain.ai.voice.AiVoiceSnapshot;
import com.ggec.iot.domain.ai.voice.VoiceDuplex;
import com.ggec.iot.ui.ai.common.AiMessages;

import org.junit.Test;

import java.util.List;

/**
 * {@link AiCallUiState} 直接映射单测。
 */
public class AiCallUiStateTest {

    @Test
    public void idleProvidesSafeInitialState() {
        AiCallUiState idle = AiCallUiState.idle(VoiceDuplex.FULL_DUPLEX);
        assertEquals(AiCallUiState.Phase.IDLE, idle.phase());
        assertEquals(R.string.ai_call_phase_idle, idle.title());
        assertEquals(VoiceDuplex.FULL_DUPLEX, idle.duplex());
        assertEquals(AiAudioRoute.SPEAKER, idle.route());
        assertFalse(idle.bluetoothAvailable());
        assertNull(idle.bluetoothDeviceName());
        assertTrue(idle.captionsVisible());
        assertFalse(idle.live());
        assertFalse(idle.ended());
    }

    @Test
    public void connectingAndPermissionDeniedProvideSafeInitialStates() {
        AiCallUiState connecting = AiCallUiState.connecting(VoiceDuplex.FULL_DUPLEX);
        assertEquals(AiCallUiState.Phase.CONNECTING, connecting.phase());
        assertEquals(R.string.ai_call_phase_connecting, connecting.title());
        assertEquals(VoiceDuplex.FULL_DUPLEX, connecting.duplex());
        assertEquals(AiAudioRoute.SPEAKER, connecting.route());
        assertTrue(connecting.captionsVisible());

        AiCallUiState denied = AiCallUiState.permissionDenied();
        assertEquals(AiCallUiState.Phase.PERMISSION_DENIED, denied.phase());
        assertEquals(R.string.ai_call_no_permission, denied.title());
        assertFalse(denied.live());
        assertFalse("权限被拒不是「已结束」，会话从未开始", denied.ended());
    }

    @Test
    public void mapsListeningWithBluetoothRouteAndMicMute() {
        AiAudioRouteSnapshot bt = new AiAudioRouteSnapshot(AiAudioRoute.BLUETOOTH, true, "HS02");
        AiVoiceSnapshot snapshot = new AiVoiceSnapshot(
                AiVoiceSnapshot.State.LISTENING,
                List.of(),
                0.4f,
                null,
                VoiceDuplex.FULL_DUPLEX,
                true,
                bt
        );

        AiCallUiState state = AiCallUiState.fromSnapshot(snapshot);
        assertEquals(AiCallUiState.Phase.LISTENING, state.phase());
        assertEquals(R.string.ai_call_phase_listening, state.title());
        assertTrue(state.live());
        assertFalse(state.interruptible());
        assertTrue(state.micMuted());
        assertFalse(state.ended());
        assertEquals(VoiceDuplex.FULL_DUPLEX, state.duplex());
        assertEquals(AiAudioRoute.BLUETOOTH, state.route());
        assertTrue(state.bluetoothAvailable());
        assertEquals("HS02", state.bluetoothDeviceName());
    }

    @Test
    public void mapsSpeakingAndThinkingAsInterruptible() {
        AiCallUiState thinking = AiCallUiState.fromSnapshot(new AiVoiceSnapshot(
                AiVoiceSnapshot.State.THINKING, List.of(), 0f, null,
                VoiceDuplex.HALF_DUPLEX, false));
        assertEquals(AiCallUiState.Phase.THINKING, thinking.phase());
        assertTrue(thinking.live());
        assertTrue(thinking.interruptible());

        AiCallUiState speaking = AiCallUiState.fromSnapshot(new AiVoiceSnapshot(
                AiVoiceSnapshot.State.SPEAKING, List.of(), 0f, null,
                VoiceDuplex.HALF_DUPLEX, false));
        assertEquals(AiCallUiState.Phase.SPEAKING, speaking.phase());
        assertTrue(speaking.live());
        assertTrue(speaking.interruptible());
    }

    @Test
    public void mapsFailedRetryableAndAuthActionsAndEnded() {
        AiCallUiState retryable = AiCallUiState.fromSnapshot(new AiVoiceSnapshot(
                AiVoiceSnapshot.State.FAILED, List.of(), 0f,
                new AiFailure(AiFailureKind.NETWORK, "dropped"),
                VoiceDuplex.HALF_DUPLEX, false));
        assertEquals(AiCallUiState.Phase.OFFLINE, retryable.phase());
        assertEquals(AiCallUiState.Action.RETRY, retryable.action());
        assertEquals(Integer.valueOf(AiMessages.failure(AiFailureKind.NETWORK)), retryable.reason());
        assertTrue(retryable.ended());
        assertFalse(retryable.live());

        AiCallUiState auth = AiCallUiState.fromSnapshot(new AiVoiceSnapshot(
                AiVoiceSnapshot.State.FAILED, List.of(), 0f,
                new AiFailure(AiFailureKind.AUTHENTICATION, "bad key"),
                VoiceDuplex.HALF_DUPLEX, false));
        assertEquals(AiCallUiState.Action.SETTINGS, auth.action());
        assertEquals(Integer.valueOf(AiMessages.failure(AiFailureKind.AUTHENTICATION)), auth.reason());

        AiCallUiState ended = AiCallUiState.fromSnapshot(new AiVoiceSnapshot(
                AiVoiceSnapshot.State.ENDED, List.of(), 0f, null,
                VoiceDuplex.HALF_DUPLEX, false));
        assertEquals(AiCallUiState.Phase.OFFLINE, ended.phase());
        assertEquals(AiCallUiState.Action.NONE, ended.action());
        assertTrue(ended.ended());
        assertFalse(ended.live());
    }

    @Test
    public void formatsDurationAndAppliesWithersImmutably() {
        AiAudioRouteSnapshot earpiece = new AiAudioRouteSnapshot(AiAudioRoute.EARPIECE, true, "WY01");
        AiCallUiState base = AiCallUiState.connecting()
                .withDurationSeconds(125)
                .withAudioRoute(earpiece)
                .withCaptionsVisible(false)
                .withMicMuted(true)
                .withDuplex(VoiceDuplex.FULL_DUPLEX);

        assertEquals("02:05", base.formattedDuration());
        assertEquals(AiAudioRoute.EARPIECE, base.route());
        assertTrue(base.bluetoothAvailable());
        assertEquals("WY01", base.bluetoothDeviceName());
        assertFalse(base.captionsVisible());
        assertTrue(base.micMuted());
        assertEquals(VoiceDuplex.FULL_DUPLEX, base.duplex());
    }
}
