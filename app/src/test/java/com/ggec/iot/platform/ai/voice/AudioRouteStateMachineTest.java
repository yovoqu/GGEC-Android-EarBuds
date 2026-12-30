package com.ggec.iot.platform.ai.voice;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.domain.ai.port.AiAudioRoute;
import com.ggec.iot.domain.ai.port.AiAudioRouteSnapshot;
import com.ggec.iot.platform.ai.voice.AudioRouteStateMachine.Action;
import com.ggec.iot.platform.ai.voice.AudioRouteStateMachine.CommunicationDevice;
import com.ggec.iot.platform.ai.voice.AudioRouteStateMachine.Event;
import com.ggec.iot.platform.ai.voice.AudioRouteStateMachine.FocusState;
import com.ggec.iot.platform.ai.voice.AudioRouteStateMachine.Lifecycle;
import com.ggec.iot.platform.ai.voice.AudioRouteStateMachine.Model;
import com.ggec.iot.platform.ai.voice.AudioRouteStateMachine.Transition;

import org.junit.Test;

import java.util.List;

/**
 * {@link AudioRouteStateMachine} 纯状态机单测：
 * 验证标准通信模式路由、蓝牙接入自动接管与拔出回退、用户固定扬声器不被无关事件抢回、
 * 静音保档、漂移重锚定与释放幂等。
 */
public class AudioRouteStateMachineTest {

    @Test
    public void initialModelDefaultsToReleasedSpeaker() {
        Model initial = Model.initial();
        assertEquals(Lifecycle.RELEASED, initial.lifecycle());
        assertEquals(CommunicationDevice.SPEAKER, initial.activeDevice());
        assertFalse(initial.muted());
        assertFalse(initial.bluetoothAvailable());
        assertNull(initial.bluetoothDeviceName());
        assertEquals(1f, initial.volume(), 0.0001f);
        assertEquals(AiAudioRouteSnapshot.speaker(), initial.toSnapshot());
    }

    @Test
    public void activateUsesBluetoothWhenAvailableElseSpeaker() {
        Transition speakerActive = AudioRouteStateMachine.reduce(
                Model.initial(), new Event.Activate());
        assertEquals(Lifecycle.ACTIVE, speakerActive.model().lifecycle());
        assertEquals(CommunicationDevice.SPEAKER, speakerActive.model().activeDevice());
        assertEquals(List.of(
                new Action.ApplySystemRoute(CommunicationDevice.SPEAKER),
                new Action.SetVolume(1f)
        ), speakerActive.actions());

        Model btReady = AudioRouteStateMachine.reduce(
                Model.initial(), new Event.BluetoothAvailabilityChanged(true, "  HS02  ")).model();
        assertEquals(AiAudioRoute.BLUETOOTH, btReady.effectiveRoute());
        assertEquals("HS02", btReady.bluetoothDeviceName());

        Transition btActive = AudioRouteStateMachine.reduce(btReady, new Event.Activate());
        assertEquals(Lifecycle.ACTIVE, btActive.model().lifecycle());
        assertEquals(CommunicationDevice.BLUETOOTH, btActive.model().activeDevice());
        assertEquals(List.of(
                new Action.ApplySystemRoute(CommunicationDevice.BLUETOOTH),
                new Action.SetVolume(1f)
        ), btActive.actions());
    }

    @Test
    public void bluetoothHotPlugConnectAndDisconnectAutoRoutesDuringCall() {
        Model activeSpeaker = AudioRouteStateMachine.reduce(
                Model.initial(), new Event.Activate()).model();

        // 通话中连上蓝牙耳机：自动切到蓝牙双向通话通道
        Transition btConnected = AudioRouteStateMachine.reduce(
                activeSpeaker, new Event.BluetoothAvailabilityChanged(true, "HS02"));
        assertEquals(CommunicationDevice.BLUETOOTH, btConnected.model().activeDevice());
        assertEquals(AiAudioRoute.BLUETOOTH, btConnected.model().effectiveRoute());
        assertTrue(btConnected.model().toSnapshot().bluetoothAvailable());
        assertEquals(List.of(new Action.ApplySystemRoute(CommunicationDevice.BLUETOOTH)),
                btConnected.actions());

        // 通话中途蓝牙断开：自动回退到扬声器
        Transition btDisconnected = AudioRouteStateMachine.reduce(
                btConnected.model(), new Event.BluetoothAvailabilityChanged(false, null));
        assertEquals(CommunicationDevice.SPEAKER, btDisconnected.model().activeDevice());
        assertEquals(AiAudioRoute.SPEAKER, btDisconnected.model().effectiveRoute());
        assertFalse(btDisconnected.model().toSnapshot().bluetoothAvailable());
        assertNull(btDisconnected.model().bluetoothDeviceName());
        assertEquals(List.of(new Action.ApplySystemRoute(CommunicationDevice.SPEAKER)),
                btDisconnected.actions());
    }

    @Test
    public void userPinnedSpeakerIsPreservedAcrossRedundantBtUpdatesUntilBtReconnects() {
        Model btActive = AudioRouteStateMachine.reduce(
                AudioRouteStateMachine.reduce(
                        Model.initial(),
                        new Event.BluetoothAvailabilityChanged(true, "HS02")).model(),
                new Event.Activate()).model();

        // 用户手动切到扬声器
        Transition toSpeaker = AudioRouteStateMachine.reduce(
                btActive, new Event.SelectRoute(AiAudioRoute.SPEAKER));
        assertTrue(toSpeaker.model().userPinnedNonBluetooth());
        assertEquals(CommunicationDevice.SPEAKER, toSpeaker.model().activeDevice());
        assertEquals(List.of(new Action.ApplySystemRoute(CommunicationDevice.SPEAKER)),
                toSpeaker.actions());

        // 冗余的蓝牙同名刷新不得抢回路由
        Transition redundantBt = AudioRouteStateMachine.reduce(
                toSpeaker.model(), new Event.BluetoothAvailabilityChanged(true, "HS02"));
        assertEquals(CommunicationDevice.SPEAKER, redundantBt.model().activeDevice());
        assertTrue(redundantBt.actions().isEmpty());

        // 蓝牙断开再重连：视为新设备接入，重新自动接管
        Model afterDrop = AudioRouteStateMachine.reduce(
                redundantBt.model(), new Event.BluetoothAvailabilityChanged(false, null)).model();
        Transition reconnected = AudioRouteStateMachine.reduce(
                afterDrop, new Event.BluetoothAvailabilityChanged(true, "HS02"));
        assertEquals(CommunicationDevice.BLUETOOTH, reconnected.model().activeDevice());
        assertFalse(reconnected.model().userPinnedNonBluetooth());
        assertEquals(List.of(new Action.ApplySystemRoute(CommunicationDevice.BLUETOOTH)),
                reconnected.actions());
    }

    @Test
    public void selectBluetoothIgnoredWhenBluetoothUnavailable() {
        Model active = AudioRouteStateMachine.reduce(Model.initial(), new Event.Activate()).model();
        Transition ignored = AudioRouteStateMachine.reduce(
                active, new Event.SelectRoute(AiAudioRoute.BLUETOOTH));
        assertEquals(CommunicationDevice.SPEAKER, ignored.model().activeDevice());
        assertTrue(ignored.actions().isEmpty());
    }

    @Test
    public void mutePreservesUnderlyingDeviceAndOnlySetsVolume() {
        Model btActive = AudioRouteStateMachine.reduce(
                AudioRouteStateMachine.reduce(
                        Model.initial(),
                        new Event.BluetoothAvailabilityChanged(true, "WY01")).model(),
                new Event.Activate()).model();

        Transition muted = AudioRouteStateMachine.reduce(
                btActive, new Event.SelectRoute(AiAudioRoute.MUTED));
        assertTrue(muted.model().muted());
        assertEquals(CommunicationDevice.BLUETOOTH, muted.model().activeDevice());
        assertEquals(AiAudioRoute.MUTED, muted.model().effectiveRoute());
        assertEquals(0f, muted.model().volume(), 0.0001f);
        assertEquals(List.of(new Action.SetVolume(0f)), muted.actions());

        Transition unmutedBt = AudioRouteStateMachine.reduce(
                muted.model(), new Event.SelectRoute(AiAudioRoute.BLUETOOTH));
        assertFalse(unmutedBt.model().muted());
        assertEquals(1f, unmutedBt.model().volume(), 0.0001f);
        assertEquals(List.of(
                new Action.ApplySystemRoute(CommunicationDevice.BLUETOOTH),
                new Action.SetVolume(1f)
        ), unmutedBt.actions());
    }

    @Test
    public void communicationDeviceDriftReanchorsOnlyWhenActive() {
        Transition ignored = AudioRouteStateMachine.reduce(
                Model.initial(), new Event.CommunicationDeviceDrifted());
        assertTrue(ignored.actions().isEmpty());

        Model active = AudioRouteStateMachine.reduce(
                Model.initial(), new Event.Activate()).model();
        Transition reanchored = AudioRouteStateMachine.reduce(
                active, new Event.CommunicationDeviceDrifted());
        assertEquals(List.of(new Action.ApplySystemRoute(CommunicationDevice.SPEAKER)),
                reanchored.actions());
    }

    @Test
    public void selectRouteBeforeActivateStagesWithoutSystemSideEffects() {
        Transition staged = AudioRouteStateMachine.reduce(
                Model.initial(), new Event.SelectRoute(AiAudioRoute.EARPIECE));
        assertEquals(Lifecycle.RELEASED, staged.model().lifecycle());
        assertEquals(CommunicationDevice.EARPIECE, staged.model().activeDevice());
        assertEquals(AiAudioRoute.EARPIECE, staged.model().effectiveRoute());
        assertTrue(staged.actions().isEmpty());
    }

    @Test
    public void releaseRestoresSystemRouteIdempotently() {
        Model active = AudioRouteStateMachine.reduce(
                Model.initial(), new Event.Activate()).model();

        Transition released = AudioRouteStateMachine.reduce(active, new Event.Release());
        assertEquals(Lifecycle.RELEASED, released.model().lifecycle());
        assertEquals(List.of(new Action.RestoreSystemRoute()), released.actions());

        Transition releasedAgain = AudioRouteStateMachine.reduce(
                released.model(), new Event.Release());
        assertTrue(releasedAgain.actions().isEmpty());
    }

    @Test
    public void releaseResetsMutedSoNextCallStartsAudible() {
        Model active = AudioRouteStateMachine.reduce(
                Model.initial(), new Event.Activate()).model();
        Model muted = AudioRouteStateMachine.reduce(
                active, new Event.SelectRoute(AiAudioRoute.MUTED)).model();
        assertTrue(muted.muted());

        Model released = AudioRouteStateMachine.reduce(muted, new Event.Release()).model();
        assertFalse("挂断释放时必须复位输出静音，下一通不能默认静音", released.muted());
        assertEquals(AiAudioRoute.SPEAKER, released.effectiveRoute());

        Transition nextCall = AudioRouteStateMachine.reduce(released, new Event.Activate());
        assertFalse(nextCall.model().muted());
        assertEquals(1f, nextCall.model().volume(), 0.0001f);
        assertTrue(nextCall.actions().contains(new Action.SetVolume(1f)));
    }

    @Test
    public void audioFocusTransientLossSilencesSuppressesDriftAndGainReanchorsRoute() {
        Model btReady = AudioRouteStateMachine.reduce(
                Model.initial(), new Event.BluetoothAvailabilityChanged(true, "HS02")).model();
        Model active = AudioRouteStateMachine.reduce(btReady, new Event.Activate()).model();

        // 系统来电/其他应用抢占焦点：降为静音，不主动抢回通信设备
        Transition lost = AudioRouteStateMachine.reduce(
                active, new Event.AudioFocusChanged(FocusState.TRANSIENT_LOSS));
        assertEquals(FocusState.TRANSIENT_LOSS, lost.model().focusState());
        assertEquals(0f, lost.model().volume(), 0.0001f);
        assertEquals(List.of(new Action.SetVolume(0f)), lost.actions());

        Transition driftDuringLoss = AudioRouteStateMachine.reduce(
                lost.model(), new Event.CommunicationDeviceDrifted());
        assertTrue("丢失焦点期间不得与系统电话抢占通信设备", driftDuringLoss.actions().isEmpty());

        // 焦点恢复：重新锚定当前通信设备并恢复正常音量
        Transition regained = AudioRouteStateMachine.reduce(
                lost.model(), new Event.AudioFocusChanged(FocusState.GAINED));
        assertEquals(FocusState.GAINED, regained.model().focusState());
        assertEquals(1f, regained.model().volume(), 0.0001f);
        assertEquals(List.of(
                new Action.ApplySystemRoute(CommunicationDevice.BLUETOOTH),
                new Action.SetVolume(1f)
        ), regained.actions());
    }

    @Test
    public void audioFocusDuckingReducesVolumeAndRestoresOnGain() {
        Model active = AudioRouteStateMachine.reduce(
                Model.initial(), new Event.Activate()).model();

        Transition ducked = AudioRouteStateMachine.reduce(
                active, new Event.AudioFocusChanged(FocusState.DUCKED));
        assertEquals(0.25f, ducked.model().volume(), 0.0001f);
        assertEquals(List.of(new Action.SetVolume(0.25f)), ducked.actions());

        // 若此时用户切为扬声器静音，重获焦点也不能解除用户手动静音
        Model userMuted = AudioRouteStateMachine.reduce(
                ducked.model(), new Event.SelectRoute(AiAudioRoute.MUTED)).model();
        Transition regainedWhileMuted = AudioRouteStateMachine.reduce(
                userMuted, new Event.AudioFocusChanged(FocusState.GAINED));
        assertEquals(0f, regainedWhileMuted.model().volume(), 0.0001f);
        assertTrue(regainedWhileMuted.actions().isEmpty());
    }

    @Test
    public void audioFocusDuckingAndLossApplyVolumeEvenWhenReleasedForMediaUsagePlayback() {
        Model released = Model.initial();
        assertEquals(Lifecycle.RELEASED, released.lifecycle());

        Transition ducked = AudioRouteStateMachine.reduce(
                released, new Event.AudioFocusChanged(FocusState.DUCKED));
        assertEquals(Lifecycle.RELEASED, ducked.model().lifecycle());
        assertEquals(FocusState.DUCKED, ducked.model().focusState());
        assertEquals(0.25f, ducked.model().volume(), 0.0001f);
        assertEquals(List.of(new Action.SetVolume(0.25f)), ducked.actions());

        Transition lost = AudioRouteStateMachine.reduce(
                ducked.model(), new Event.AudioFocusChanged(FocusState.TRANSIENT_LOSS));
        assertEquals(0f, lost.model().volume(), 0.0001f);
        assertEquals(List.of(new Action.SetVolume(0f)), lost.actions());

        // RELEASED 态重获焦点只恢复音量，绝不拉起 MODE_IN_COMMUNICATION 路由
        Transition regained = AudioRouteStateMachine.reduce(
                lost.model(), new Event.AudioFocusChanged(FocusState.GAINED));
        assertEquals(Lifecycle.RELEASED, regained.model().lifecycle());
        assertEquals(1f, regained.model().volume(), 0.0001f);
        assertEquals(List.of(new Action.SetVolume(1f)), regained.actions());
    }
}
