package com.ggec.iot.domain.ai.voice;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.port.AiAudioRoute;
import com.ggec.iot.domain.ai.port.AiAudioRouteSnapshot;

import org.junit.Test;

import java.util.List;

public class VoiceCallReducerTest {

    private static final String ITEM = "item-1";

    private VoiceCallReducer.Model model =
            VoiceCallReducer.Model.initial(VoiceDuplex.HALF_DUPLEX);

    private VoiceCallReducer.Transition send(VoiceCallEvent event, long now) {
        VoiceCallReducer.Transition transition = VoiceCallReducer.reduce(model, event, now);
        model = transition.model();
        return transition;
    }

    private boolean has(VoiceCallReducer.Transition transition, Class<?> type) {
        return transition.effects().stream().anyMatch(type::isInstance);
    }

    @Test
    public void userTranscriptAppendsUserTurn() {
        send(new VoiceCallEvent.Start(), 1000);
        send(new VoiceCallEvent.Opened(24_000), 1000);
        send(new VoiceCallEvent.UserTranscript("今天天气如何", "user-item-1"), 1050);

        assertEquals(1, model.turns().size());
        AiVoiceSnapshot.Turn turn = model.turns().get(0);
        assertTrue(turn.user());
        assertEquals("今天天气如何", turn.text());
        assertTrue(turn.finalTranscript());

        send(new VoiceCallEvent.AssistantText("今天晴空万里"), 1100);
        assertEquals(2, model.turns().size());
        assertFalse(model.turns().get(1).user());
        assertEquals("今天晴空万里", model.turns().get(1).text());
    }

    @Test
    public void responseDoneWithAudioGoesThroughDrainingUsingActualSampleRate() {
        send(new VoiceCallEvent.Start(), 1000);
        send(new VoiceCallEvent.Opened(24_000), 1000);
        send(new VoiceCallEvent.AssistantText("你好"), 1100);
        // 16kHz, 16000 bytes = 8000 samples = 500ms -> ScheduleDrain(500 + 120)
        VoiceCallReducer.Transition audio = send(new VoiceCallEvent.AssistantAudio(
                new byte[16_000], 16_000, ITEM, 0), 1200);

        assertEquals(VoiceCallState.SPEAKING, model.state());
        assertTrue(has(audio, VoiceCallEffect.StartPlayback.class));
        assertTrue(has(audio, VoiceCallEffect.PlayAudio.class));

        VoiceCallReducer.Transition done = send(new VoiceCallEvent.ResponseDone(), 1300);
        assertEquals(VoiceCallState.DRAINING, model.state());
        VoiceCallEffect.ScheduleDrain drain = done.effects().stream()
                .filter(VoiceCallEffect.ScheduleDrain.class::isInstance)
                .map(VoiceCallEffect.ScheduleDrain.class::cast)
                .findFirst()
                .orElseThrow();
        assertEquals(620L, drain.delayMillis());

        send(new VoiceCallEvent.PlaybackDrained(), 1930);
        assertEquals(VoiceCallState.LISTENING, model.state());
        assertEquals(0L, model.audioMicros());
    }

    @Test
    public void responseDoneWithoutAudioGoesStraightToListening() {
        send(new VoiceCallEvent.Start(), 1000);
        send(new VoiceCallEvent.Opened(24_000), 1000);
        send(new VoiceCallEvent.AssistantText("只返回文字"), 1100);
        send(new VoiceCallEvent.ResponseDone(), 1200);
        assertEquals(VoiceCallState.LISTENING, model.state());
        assertTrue(model.turns().get(0).finalTranscript());
    }

    @Test
    public void halfDuplexClosesUplinkWhileAssistantIsActive() {
        send(new VoiceCallEvent.Start(), 1000);
        VoiceCallReducer.Transition opened = send(new VoiceCallEvent.Opened(16_000), 1000);
        assertTrue("聆听时必须开上行", model.uplinkEnabled());
        assertTrue(has(opened, VoiceCallEffect.StartUplink.class));
        assertTrue(has(opened, VoiceCallEffect.SetUplinkEnabled.class));

        send(new VoiceCallEvent.AssistantText("说"), 1100);
        assertFalse("半双工：思考/说话期间必须关上行", model.uplinkEnabled());

        send(new VoiceCallEvent.AssistantAudio(new byte[480], 24_000, ITEM, 0), 1200);
        assertFalse(model.uplinkEnabled());

        send(new VoiceCallEvent.ResponseDone(), 1300);
        send(new VoiceCallEvent.PlaybackDrained(), 2000);
        assertTrue("播完回到聆听才重新开麦", model.uplinkEnabled());
    }

    @Test
    public void halfDuplexIgnoresSpeechStartedWhileAssistantIsSpeaking() {
        send(new VoiceCallEvent.Start(), 1000);
        send(new VoiceCallEvent.Opened(24_000), 1000);
        send(new VoiceCallEvent.AssistantText("说"), 1100);
        send(new VoiceCallEvent.AssistantAudio(new byte[480], 24_000, ITEM, 0), 1200);

        VoiceCallReducer.Transition echo = send(new VoiceCallEvent.SpeechStarted(), 1300);

        assertEquals("回声称不上插话", VoiceCallState.SPEAKING, model.state());
        assertTrue("不许因为回声中止当前回答", echo.effects().isEmpty());
    }

    @Test
    public void fullDuplexBargeInStopsAssistantAndSkipsCancelWhenGeneratingFinished() {
        model = VoiceCallReducer.Model.initial(VoiceDuplex.FULL_DUPLEX);
        send(new VoiceCallEvent.Start(), 1000);
        send(new VoiceCallEvent.Opened(24_000), 1000);
        send(new VoiceCallEvent.AssistantAudio(new byte[480], 24_000, ITEM, 0), 1200);
        assertTrue("全双工播放期间上行保持开启", model.uplinkEnabled());

        VoiceCallReducer.Transition barge = send(new VoiceCallEvent.SpeechStarted(), 1300);

        assertEquals(VoiceCallState.LISTENING, model.state());
        assertTrue(has(barge, VoiceCallEffect.StopAssistant.class));
        assertTrue(stopAssistantCancels(barge));
    }

    @Test
    public void interruptWhileDrainingDoesNotCancelGeneration() {
        send(new VoiceCallEvent.Start(), 1000);
        send(new VoiceCallEvent.Opened(24_000), 1000);
        send(new VoiceCallEvent.AssistantAudio(new byte[480], 24_000, ITEM, 0), 1200);
        send(new VoiceCallEvent.ResponseDone(), 1300);
        assertEquals(VoiceCallState.DRAINING, model.state());

        VoiceCallReducer.Transition interrupted = send(new VoiceCallEvent.Interrupt(), 1400);

        assertEquals(VoiceCallState.LISTENING, model.state());
        assertTrue(has(interrupted, VoiceCallEffect.StopAssistant.class));
        assertFalse("生成已经结束，不需要多余 cancel", stopAssistantCancels(interrupted));
    }

    @Test
    public void speechStartedWhileListeningDoesNotStopAssistant() {
        send(new VoiceCallEvent.Start(), 1000);
        send(new VoiceCallEvent.Opened(24_000), 1000);
        VoiceCallReducer.Transition transition = send(new VoiceCallEvent.SpeechStarted(), 1100);
        assertEquals(VoiceCallState.LISTENING, model.state());
        assertFalse(has(transition, VoiceCallEffect.StopAssistant.class));
    }

    @Test
    public void mutedClosesUplinkAndReturnsWhenUnmuted() {
        send(new VoiceCallEvent.Start(), 1000);
        send(new VoiceCallEvent.Opened(24_000), 1000);
        VoiceCallReducer.Transition muted = send(new VoiceCallEvent.SetMicMuted(true), 1100);
        assertEquals(VoiceCallState.LISTENING, model.state());
        assertTrue(model.micMuted());
        assertFalse(model.uplinkEnabled());
        assertTrue(has(muted, VoiceCallEffect.SetUplinkEnabled.class));

        send(new VoiceCallEvent.SetMicMuted(false), 1200);
        assertEquals(VoiceCallState.LISTENING, model.state());
        assertFalse(model.micMuted());
        assertTrue(model.uplinkEnabled());
    }

    @Test
    public void mutedWhileSpeakingDoesNotAffectSpeakingStateAndPlayback() {
        send(new VoiceCallEvent.Start(), 1000);
        send(new VoiceCallEvent.Opened(24_000), 1000);
        send(new VoiceCallEvent.AssistantAudio(new byte[480], 24_000, ITEM, 0), 1100);
        assertEquals(VoiceCallState.SPEAKING, model.state());

        send(new VoiceCallEvent.SetMicMuted(true), 1200);
        assertEquals(VoiceCallState.SPEAKING, model.state());
        assertTrue(model.micMuted());
        assertFalse(model.uplinkEnabled());

        send(new VoiceCallEvent.ResponseDone(), 1300);
        send(new VoiceCallEvent.PlaybackDrained(), 1400);
        assertEquals(VoiceCallState.LISTENING, model.state());
        assertFalse(model.uplinkEnabled());
    }

    @Test
    public void stopIsTerminalAndIdempotent() {
        send(new VoiceCallEvent.Start(), 1000);
        VoiceCallReducer.Transition stop = send(new VoiceCallEvent.Stop(), 1100);
        assertEquals(VoiceCallState.ENDED, model.state());
        assertTrue(has(stop, VoiceCallEffect.StopUplink.class));
        VoiceCallReducer.Transition again = send(new VoiceCallEvent.Start(), 1200);
        assertEquals(VoiceCallState.ENDED, model.state());
        assertTrue(again.effects().isEmpty());
    }

    @Test
    public void lateEventsAfterTerminalAreIgnored() {
        send(new VoiceCallEvent.Start(), 1000);
        send(new VoiceCallEvent.Stop(), 1100);
        VoiceCallReducer.Transition late = send(new VoiceCallEvent.AssistantAudio(
                new byte[480], 24_000, ITEM, 0), 1200);
        assertTrue(late.effects().isEmpty());
        assertEquals(VoiceCallState.ENDED, model.state());
    }

    @Test
    public void setDuplexBeforeOpenedUpdatesModelWithoutEmittingUplinkPrematurely() {
        send(new VoiceCallEvent.Start(), 1000);
        VoiceCallReducer.Transition switched =
                send(new VoiceCallEvent.SetDuplex(VoiceDuplex.FULL_DUPLEX), 1100);
        assertEquals(VoiceDuplex.FULL_DUPLEX, model.duplex());
        assertFalse(has(switched, VoiceCallEffect.SetUplinkEnabled.class));
        assertFalse(model.uplinkEnabled());

        VoiceCallReducer.Transition opened = send(new VoiceCallEvent.Opened(16_000), 1200);
        assertEquals(VoiceDuplex.FULL_DUPLEX, model.duplex());
        assertTrue(model.uplinkEnabled());
        assertTrue(has(opened, VoiceCallEffect.StartUplink.class));
        assertTrue(has(opened, VoiceCallEffect.SetUplinkEnabled.class));
    }

    @Test
    public void micMutedBeforeStartAndOpenedIsPreserved() {
        send(new VoiceCallEvent.SetMicMuted(true), 900);
        send(new VoiceCallEvent.Start(), 1000);
        assertTrue(model.micMuted());

        VoiceCallReducer.Transition opened = send(new VoiceCallEvent.Opened(24_000), 1200);
        assertTrue(has(opened, VoiceCallEffect.StartUplink.class));
        assertTrue(model.micMuted());
        assertFalse(model.uplinkEnabled());
        assertFalse(has(opened, VoiceCallEffect.SetUplinkEnabled.class));
    }

    @Test
    public void audioRouteChangesUpdateModelAndPublishWithoutResettingState() {
        AiAudioRouteSnapshot bt = new AiAudioRouteSnapshot(AiAudioRoute.BLUETOOTH, true, "Buds");

        send(new VoiceCallEvent.Start(), 1000);
        send(new VoiceCallEvent.Opened(24_000), 1100);
        VoiceCallReducer.Transition changed =
                send(new VoiceCallEvent.AudioRouteChanged(bt), 1200);
        assertTrue(has(changed, VoiceCallEffect.Publish.class));
        assertEquals(bt, model.audioRoute());
        assertEquals(VoiceCallState.LISTENING, model.state());
    }

    @Test
    public void setDuplexDynamicallyUpdatesUplinkAndInterruptionStrategy() {
        send(new VoiceCallEvent.Start(), 1000);
        send(new VoiceCallEvent.Opened(24_000), 1000);
        send(new VoiceCallEvent.AssistantAudio(new byte[480], 24_000, ITEM, 0), 1200);
        assertFalse(model.uplinkEnabled());
        assertEquals(VoiceCallState.SPEAKING, model.state());
        assertTrue(send(new VoiceCallEvent.SpeechStarted(), 1250).effects().isEmpty());

        VoiceCallReducer.Transition toFull =
                send(new VoiceCallEvent.SetDuplex(VoiceDuplex.FULL_DUPLEX), 1300);
        assertEquals(VoiceDuplex.FULL_DUPLEX, model.duplex());
        assertTrue(model.uplinkEnabled());
        assertTrue(has(toFull, VoiceCallEffect.SetUplinkEnabled.class));
        assertTrue(has(toFull, VoiceCallEffect.Publish.class));

        VoiceCallReducer.Transition barge = send(new VoiceCallEvent.SpeechStarted(), 1350);
        assertTrue(has(barge, VoiceCallEffect.StopAssistant.class));
        assertEquals(VoiceCallState.LISTENING, model.state());

        send(new VoiceCallEvent.AssistantAudio(new byte[480], 24_000, ITEM, 0), 1400);
        VoiceCallReducer.Transition toHalf =
                send(new VoiceCallEvent.SetDuplex(VoiceDuplex.HALF_DUPLEX), 1500);
        assertEquals(VoiceDuplex.HALF_DUPLEX, model.duplex());
        assertFalse(model.uplinkEnabled());
        assertTrue(has(toHalf, VoiceCallEffect.SetUplinkEnabled.class));
        assertTrue(has(toHalf, VoiceCallEffect.Publish.class));
        assertTrue(send(new VoiceCallEvent.SpeechStarted(), 1550).effects().isEmpty());
    }

    @Test
    public void startStopsAssistantAndResetsPlayback() {
        send(new VoiceCallEvent.Start(), 1000);
        send(new VoiceCallEvent.Opened(24_000), 1000);
        send(new VoiceCallEvent.AssistantText("上一轮"), 1100);
        send(new VoiceCallEvent.AssistantAudio(new byte[480], 24_000, ITEM, 0), 1200);
        assertEquals(VoiceCallState.SPEAKING, model.state());
        assertTrue(model.playbackStarted());

        VoiceCallReducer.Transition restart = send(new VoiceCallEvent.Start(), 1300);

        assertEquals(VoiceCallState.CONNECTING, model.state());
        assertTrue("重开一路通话必须先停掉上一路的助手发言",
                has(restart, VoiceCallEffect.StopAssistant.class));
        assertTrue("生成还没结束，必须让服务端取消", stopAssistantCancels(restart));
        assertTrue("播放通道必须显式关掉", has(restart, VoiceCallEffect.StopPlayback.class));
        assertFalse("播放状态必须复位", model.playbackStarted());
        assertEquals(0, model.playbackSampleRateHz());
        assertEquals(0L, model.audioMicros());
        assertNull(model.assistantTurnId());
        assertFalse(model.uplinkEnabled());
        assertTrue("上一轮的回合要被定稿，不能一直挂在流式态",
                model.turns().get(0).finalTranscript());
    }

    @Test
    public void assistantTextAndAudioBeforeOpenedAreIgnored() {
        send(new VoiceCallEvent.Start(), 1000);

        VoiceCallReducer.Transition text = send(new VoiceCallEvent.AssistantText("提前到达"), 1050);
        VoiceCallReducer.Transition audio = send(
                new VoiceCallEvent.AssistantAudio(new byte[480], 24_000, ITEM, 0), 1060);

        assertEquals("链路没开，状态不许被下行数据推动", VoiceCallState.CONNECTING, model.state());
        assertTrue(text.effects().isEmpty());
        assertTrue(audio.effects().isEmpty());
        assertTrue(model.turns().isEmpty());
        assertFalse(model.playbackStarted());
        assertEquals(0L, model.audioMicros());
    }

    @Test
    public void idleStateAlsoRejectsAssistantOutput() {
        VoiceCallReducer.Transition text = send(new VoiceCallEvent.AssistantText("没有会话"), 900);

        assertEquals(VoiceCallState.IDLE, model.state());
        assertTrue(text.effects().isEmpty());
        assertTrue(model.turns().isEmpty());
    }

    @Test
    public void thinkingTimeoutCancelsGenerationAndReturnsToListening() {
        send(new VoiceCallEvent.Start(), 1000);
        send(new VoiceCallEvent.Opened(24_000), 1000);
        send(new VoiceCallEvent.SpeechStopped(), 1100);
        assertEquals(VoiceCallState.THINKING, model.state());
        assertFalse("半双工思考期间上行是关的", model.uplinkEnabled());

        VoiceCallReducer.Transition timeout = send(new VoiceCallEvent.Timeout(), 16_100);

        assertEquals(VoiceCallState.LISTENING, model.state());
        assertTrue(has(timeout, VoiceCallEffect.StopAssistant.class));
        assertTrue("等不到回答就要让服务端停止生成", stopAssistantCancels(timeout));
        assertTrue(has(timeout, VoiceCallEffect.Publish.class));
        assertNotNull(model.failure());
        assertEquals(AiFailureKind.TIMEOUT, model.failure().kind());
        assertTrue("回到聆听要重新开麦", model.uplinkEnabled());
    }

    @Test
    public void staleTimeoutOutsideThinkingChangesNothing() {
        send(new VoiceCallEvent.Start(), 1000);
        send(new VoiceCallEvent.Opened(24_000), 1000);

        VoiceCallReducer.Transition stale = send(new VoiceCallEvent.Timeout(), 20_000);

        assertEquals("聆听期收到过期定时不许动状态", VoiceCallState.LISTENING, model.state());
        assertTrue(stale.effects().isEmpty());
        assertNull(model.failure());
    }

    @Test
    public void assistantTextWithoutMatchingTurnFailsInsteadOfDroppingText() {
        // 人为造出"assistantTurnId 指向一条不存在的回合"的错位：正是过去静默丢文本的那种现场。
        VoiceCallReducer.Model mismatched = new VoiceCallReducer.Model(
                VoiceCallState.THINKING, List.of(), 0f, null, "turn-99", 0L, 24_000,
                false, true, 99, VoiceDuplex.HALF_DUPLEX, false, -1,
                AiAudioRouteSnapshot.speaker(), false, null);
        model = mismatched;

        VoiceCallReducer.Transition transition =
                send(new VoiceCallEvent.AssistantText("这段文字不能被吞"), 1500);

        assertEquals(VoiceCallState.FAILED, transition.model().state());
        assertNotNull(transition.model().failure());
        assertEquals(AiFailureKind.PROTOCOL, transition.model().failure().kind());
        assertTrue(has(transition, VoiceCallEffect.ReleaseAudioRoute.class));
        assertTrue(has(transition, VoiceCallEffect.CloseLink.class));
        assertTrue(has(transition, VoiceCallEffect.Publish.class));
    }

    @Test
    public void startActivatesAudioRouteAndStopReleasesIt() {
        VoiceCallReducer.Transition started = send(new VoiceCallEvent.Start(), 1000);
        assertEquals(AiAudioRouteSnapshot.speaker(), model.audioRoute());
        assertTrue(has(started, VoiceCallEffect.ActivateAudioRoute.class));

        send(new VoiceCallEvent.Opened(24_000), 1000);
        VoiceCallReducer.Transition selectBt = send(
                new VoiceCallEvent.SelectAudioRoute(AiAudioRoute.BLUETOOTH), 1100);
        assertTrue(selectBt.effects().contains(
                new VoiceCallEffect.SelectAudioRoute(AiAudioRoute.BLUETOOTH)));

        AiAudioRouteSnapshot btSnapshot = new AiAudioRouteSnapshot(
                AiAudioRoute.BLUETOOTH, true, "HS02");
        VoiceCallReducer.Transition changed = send(
                new VoiceCallEvent.AudioRouteChanged(btSnapshot), 1150);
        assertEquals(btSnapshot, model.audioRoute());
        assertTrue(has(changed, VoiceCallEffect.Publish.class));

        // 后续音频、文本与回合切换不得冲掉已同步路由。
        send(new VoiceCallEvent.SpeechStopped(), 1200);
        send(new VoiceCallEvent.AssistantText("你好"), 1300);
        send(new VoiceCallEvent.AssistantAudio(new byte[480], 24_000, ITEM, 0), 1350);
        send(new VoiceCallEvent.ResponseDone(), 1400);
        assertEquals(btSnapshot, model.audioRoute());

        VoiceCallReducer.Transition stopped = send(new VoiceCallEvent.Stop(), 1500);
        assertTrue(has(stopped, VoiceCallEffect.ReleaseAudioRoute.class));
    }

    @Test
    public void nativeFullDuplexAccumulatesUserTranscriptDeltasAndTransitionsOnOutputIdle() {
        model = VoiceCallReducer.Model.initial(VoiceDuplex.HALF_DUPLEX);
        send(new VoiceCallEvent.Start(), 1000);
        send(new VoiceCallEvent.Opened(24_000, true), 1000);
        assertTrue(model.nativeFullDuplex());
        assertEquals(VoiceCallState.LISTENING, model.state());
        assertFalse(model.interruptible());

        send(new VoiceCallEvent.UserTranscriptDelta("今天", null), 1050);
        send(new VoiceCallEvent.UserTranscriptDelta("怎么样", null), 1100);
        assertEquals(1, model.turns().size());
        assertTrue(model.turns().get(0).user());
        assertEquals("今天怎么样", model.turns().get(0).text());
        assertFalse(model.turns().get(0).finalTranscript());

        // 静音填充只播音频不进 SPEAKING
        VoiceCallReducer.Transition silence = send(
                new VoiceCallEvent.AssistantAudio(new byte[480], 24_000, null, 0, false), 1150);
        assertEquals(VoiceCallState.LISTENING, model.state());
        assertFalse(has(silence, VoiceCallEffect.ScheduleOutputIdle.class));

        // 助手文本先于音频到达：双轨并发下不强行截断用户回合，保持 LISTENING、不进 THINKING 也不触发远端静音/15秒超时
        VoiceCallReducer.Transition text = send(new VoiceCallEvent.AssistantText("挺好"), 1200);
        assertEquals(VoiceCallState.LISTENING, model.state());
        assertFalse(model.turns().get(0).finalTranscript());
        assertEquals(2, model.turns().size());
        assertFalse(model.turns().get(1).user());
        assertFalse(text.effects().contains(new VoiceCallEffect.SyncRemoteMute(true)));
        assertTrue(model.uplinkEnabled());

        // 可听音频进入 SPEAKING、预约 OutputIdle 并在半双工下同步远端静音
        VoiceCallReducer.Transition speech = send(
                new VoiceCallEvent.AssistantAudio(new byte[480], 24_000, null, 0, true), 1250);
        assertEquals(VoiceCallState.SPEAKING, model.state());
        assertTrue(has(speech, VoiceCallEffect.ScheduleOutputIdle.class));
        assertTrue(speech.effects().contains(new VoiceCallEffect.SyncRemoteMute(true)));
        assertFalse(model.uplinkEnabled());
        assertFalse("Live 模式不支持本地手动打断指令", model.interruptible());

        // OutputIdle（距用户最后发言 >= 1100ms）后定稿双轨回合、回到 LISTENING 并解除远端静音
        VoiceCallReducer.Transition idle = send(new VoiceCallEvent.OutputIdle(), 2400);
        assertEquals(VoiceCallState.LISTENING, model.state());
        assertTrue(model.turns().get(0).finalTranscript());
        assertTrue(model.turns().get(1).finalTranscript());
        assertTrue(idle.effects().contains(new VoiceCallEffect.SyncRemoteMute(false)));

        // OutputIdle 之后才到达的尾部字幕增量：直接拼入上一条助手回合，不进 THINKING 也不锁麦
        VoiceCallReducer.Transition trailingText = send(new VoiceCallEvent.AssistantText("的。"), 2450);
        assertEquals(VoiceCallState.LISTENING, model.state());
        assertEquals(2, model.turns().size());
        assertEquals("挺好的。", model.turns().get(1).text());
        assertTrue(model.turns().get(1).finalTranscript());
        assertTrue(model.uplinkEnabled());
        assertFalse(trailingText.effects().contains(new VoiceCallEffect.SyncRemoteMute(true)));
    }

    @Test
    public void nativeFullDuplexInterruptIsNoOpAndNotInterruptible() {
        model = VoiceCallReducer.Model.initial(VoiceDuplex.FULL_DUPLEX);
        send(new VoiceCallEvent.Start(), 1000);
        send(new VoiceCallEvent.Opened(24_000, true), 1000);
        send(new VoiceCallEvent.AssistantAudio(new byte[480], 24_000, null, 0, true), 1200);
        assertEquals(VoiceCallState.SPEAKING, model.state());
        assertFalse(model.interruptible());

        VoiceCallReducer.Transition interrupt = send(new VoiceCallEvent.Interrupt(), 1300);

        assertEquals(VoiceCallState.SPEAKING, model.state());
        assertTrue(interrupt.effects().isEmpty());
    }

    @Test
    public void connectingTimeoutFailsSessionAndReleasesResources() {
        send(new VoiceCallEvent.Start(), 1000);
        assertEquals(VoiceCallState.CONNECTING, model.state());

        VoiceCallReducer.Transition timeout = send(new VoiceCallEvent.Timeout(), 16_000);

        assertEquals(VoiceCallState.FAILED, model.state());
        assertNotNull(model.failure());
        assertEquals(AiFailureKind.TIMEOUT, model.failure().kind());
        assertTrue(has(timeout, VoiceCallEffect.ReleaseAudioRoute.class));
        assertTrue(has(timeout, VoiceCallEffect.CloseLink.class));
        assertTrue(has(timeout, VoiceCallEffect.Publish.class));
    }

    @Test
    public void nativeFullDuplexSyncsRemoteMuteWhenLocalMicMuted() {
        model = VoiceCallReducer.Model.initial(VoiceDuplex.FULL_DUPLEX);
        send(new VoiceCallEvent.Start(), 1000);
        send(new VoiceCallEvent.Opened(24_000, true), 1000);

        VoiceCallReducer.Transition muted = send(new VoiceCallEvent.SetMicMuted(true), 1100);
        assertTrue(muted.effects().contains(new VoiceCallEffect.SyncRemoteMute(true)));

        VoiceCallReducer.Transition unmuted = send(new VoiceCallEvent.SetMicMuted(false), 1200);
        assertTrue(unmuted.effects().contains(new VoiceCallEffect.SyncRemoteMute(false)));
    }

    private static boolean stopAssistantCancels(VoiceCallReducer.Transition transition) {
        return transition.effects().stream()
                .filter(VoiceCallEffect.StopAssistant.class::isInstance)
                .map(VoiceCallEffect.StopAssistant.class::cast)
                .anyMatch(VoiceCallEffect.StopAssistant::cancelGeneration);
    }
}
