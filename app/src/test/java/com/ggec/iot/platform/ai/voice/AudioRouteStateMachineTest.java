package com.ggec.iot.platform.ai.voice;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.domain.ai.port.AiAudioOutputRoute;
import com.ggec.iot.platform.ai.voice.AudioRouteStateMachine.Action;
import com.ggec.iot.platform.ai.voice.AudioRouteStateMachine.Event;
import com.ggec.iot.platform.ai.voice.AudioRouteStateMachine.Lifecycle;
import com.ggec.iot.platform.ai.voice.AudioRouteStateMachine.Model;
import com.ggec.iot.platform.ai.voice.AudioRouteStateMachine.PlaybackProfile;
import com.ggec.iot.platform.ai.voice.AudioRouteStateMachine.Transition;

import org.junit.Test;

import java.util.List;

/**
 * {@link AudioRouteStateMachine} 纯状态机单测：
 * 验证默认扬声器锁定通信档位、蓝牙热插拔重锚定、同组免重建、跨组自动重建、静音保档与释放幂等。
 */
public class AudioRouteStateMachineTest {

    @Test
    public void initialModelDefaultsToReleasedSpeakerCommunicationProfile() {
        Model initial = Model.initial();
        assertEquals(Lifecycle.RELEASED, initial.lifecycle());
        assertEquals(AiAudioOutputRoute.SPEAKER, initial.desiredRoute());
        assertEquals(PlaybackProfile.COMMUNICATION_SPEAKER, initial.activeProfile());
        assertFalse(initial.muted());
        assertEquals(1f, initial.volume(), 0.0001f);
    }

    @Test
    public void activateSpeakerLocksCommunicationSpeakerProfile() {
        Transition t = AudioRouteStateMachine.reduce(
                Model.initial(), new Event.Activate(AiAudioOutputRoute.SPEAKER));

        assertEquals(Lifecycle.ACTIVE, t.model().lifecycle());
        assertEquals(PlaybackProfile.COMMUNICATION_SPEAKER, t.model().activeProfile());
        assertTrue(t.model().activeProfile().usesCommunicationMode());
        assertEquals(List.of(
                new Action.ApplySystemRoute(PlaybackProfile.COMMUNICATION_SPEAKER),
                new Action.UpdateTrackDevice(PlaybackProfile.COMMUNICATION_SPEAKER),
                new Action.SetVolume(1f)
        ), t.actions());
    }

    @Test
    public void systemDevicesChangedReanchorsActiveProfileAndIgnoresReleased() {
        Transition ignored = AudioRouteStateMachine.reduce(
                Model.initial(), new Event.SystemDevicesChanged());
        assertTrue(ignored.actions().isEmpty());

        Model active = AudioRouteStateMachine.reduce(
                Model.initial(), new Event.Activate(AiAudioOutputRoute.SPEAKER)).model();
        Transition reanchored = AudioRouteStateMachine.reduce(
                active, new Event.SystemDevicesChanged());

        assertEquals(PlaybackProfile.COMMUNICATION_SPEAKER, reanchored.model().activeProfile());
        assertEquals(List.of(
                new Action.ApplySystemRoute(PlaybackProfile.COMMUNICATION_SPEAKER),
                new Action.UpdateTrackDevice(PlaybackProfile.COMMUNICATION_SPEAKER)
        ), reanchored.actions());
    }

    @Test
    public void switchingBetweenSpeakerAndEarpieceDoesNotRebuildTrack() {
        Model speaker = AudioRouteStateMachine.reduce(
                Model.initial(), new Event.Activate(AiAudioOutputRoute.SPEAKER)).model();

        Transition toEarpiece = AudioRouteStateMachine.reduce(
                speaker, new Event.SelectRoute(AiAudioOutputRoute.EARPIECE));

        assertEquals(PlaybackProfile.COMMUNICATION_EARPIECE, toEarpiece.model().activeProfile());
        assertEquals(List.of(
                new Action.ApplySystemRoute(PlaybackProfile.COMMUNICATION_EARPIECE),
                new Action.UpdateTrackDevice(PlaybackProfile.COMMUNICATION_EARPIECE)
        ), toEarpiece.actions());
    }

    @Test
    public void switchingBetweenSpeakerAndBluetoothRebuildsTrackAcrossUsageBoundary() {
        Model speaker = AudioRouteStateMachine.reduce(
                Model.initial(), new Event.Activate(AiAudioOutputRoute.SPEAKER)).model();

        Transition toBt = AudioRouteStateMachine.reduce(
                speaker, new Event.SelectRoute(AiAudioOutputRoute.BLUETOOTH));
        assertEquals(PlaybackProfile.MEDIA_BLUETOOTH, toBt.model().activeProfile());
        assertFalse(toBt.model().activeProfile().usesCommunicationMode());
        assertEquals(List.of(
                new Action.ApplySystemRoute(PlaybackProfile.MEDIA_BLUETOOTH),
                new Action.RebuildTrack(PlaybackProfile.MEDIA_BLUETOOTH)
        ), toBt.actions());

        Transition backToSpeaker = AudioRouteStateMachine.reduce(
                toBt.model(), new Event.SelectRoute(AiAudioOutputRoute.SPEAKER));
        assertEquals(PlaybackProfile.COMMUNICATION_SPEAKER, backToSpeaker.model().activeProfile());
        assertEquals(List.of(
                new Action.ApplySystemRoute(PlaybackProfile.COMMUNICATION_SPEAKER),
                new Action.RebuildTrack(PlaybackProfile.COMMUNICATION_SPEAKER)
        ), backToSpeaker.actions());
    }

    @Test
    public void mutePreservesActiveProfileAndOnlySetsVolume() {
        Model speaker = AudioRouteStateMachine.reduce(
                Model.initial(), new Event.Activate(AiAudioOutputRoute.SPEAKER)).model();

        Transition muted = AudioRouteStateMachine.reduce(
                speaker, new Event.SelectRoute(AiAudioOutputRoute.MUTED));
        assertTrue(muted.model().muted());
        assertEquals(PlaybackProfile.COMMUNICATION_SPEAKER, muted.model().activeProfile());
        assertEquals(List.of(new Action.SetVolume(0f)), muted.actions());

        Transition unmutedSame = AudioRouteStateMachine.reduce(
                muted.model(), new Event.SelectRoute(AiAudioOutputRoute.SPEAKER));
        assertFalse(unmutedSame.model().muted());
        assertEquals(List.of(
                new Action.ApplySystemRoute(PlaybackProfile.COMMUNICATION_SPEAKER),
                new Action.UpdateTrackDevice(PlaybackProfile.COMMUNICATION_SPEAKER),
                new Action.SetVolume(1f)
        ), unmutedSame.actions());

        Transition unmutedBt = AudioRouteStateMachine.reduce(
                muted.model(), new Event.SelectRoute(AiAudioOutputRoute.BLUETOOTH));
        assertFalse(unmutedBt.model().muted());
        assertEquals(PlaybackProfile.MEDIA_BLUETOOTH, unmutedBt.model().activeProfile());
        assertEquals(List.of(
                new Action.ApplySystemRoute(PlaybackProfile.MEDIA_BLUETOOTH),
                new Action.RebuildTrack(PlaybackProfile.MEDIA_BLUETOOTH),
                new Action.SetVolume(1f)
        ), unmutedBt.actions());
    }

    @Test
    public void selectRouteBeforeActivateStagesWithoutSystemSideEffects() {
        Transition staged = AudioRouteStateMachine.reduce(
                Model.initial(), new Event.SelectRoute(AiAudioOutputRoute.EARPIECE));
        assertEquals(Lifecycle.RELEASED, staged.model().lifecycle());
        assertEquals(AiAudioOutputRoute.EARPIECE, staged.model().desiredRoute());
        assertEquals(PlaybackProfile.COMMUNICATION_EARPIECE, staged.model().activeProfile());
        assertTrue(staged.actions().isEmpty());
    }

    @Test
    public void releaseRestoresSystemRouteIdempotently() {
        Model active = AudioRouteStateMachine.reduce(
                Model.initial(), new Event.Activate(AiAudioOutputRoute.SPEAKER)).model();

        Transition released = AudioRouteStateMachine.reduce(active, new Event.Release());
        assertEquals(Lifecycle.RELEASED, released.model().lifecycle());
        assertEquals(List.of(new Action.RestoreSystemRoute()), released.actions());

        Transition releasedAgain = AudioRouteStateMachine.reduce(released.model(), new Event.Release());
        assertTrue(releasedAgain.actions().isEmpty());
    }
}
