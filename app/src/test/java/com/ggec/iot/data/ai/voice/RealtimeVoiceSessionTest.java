package com.ggec.iot.data.ai.voice;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.domain.ai.model.AiChatPreferences;
import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.model.AiInteractionMode;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.port.AiAudioPlayback;
import com.ggec.iot.domain.ai.port.AiAudioRoute;
import com.ggec.iot.domain.ai.port.AiAudioRouteSnapshot;
import com.ggec.iot.domain.ai.voice.AiVoiceSnapshot;
import com.ggec.iot.domain.ai.voice.VoiceDuplex;
import com.ggec.iot.testing.ai.AiFixtures;
import com.ggec.iot.testing.ai.FakeAudioCapture;
import com.ggec.iot.testing.ai.FakeAudioPlayback;
import com.ggec.iot.testing.ai.FakeAudioRoutePort;
import com.ggec.iot.testing.ai.FakeCredentialStore;
import com.ggec.iot.testing.ai.FakeRealtimeLink;
import com.ggec.iot.testing.ai.ManualClock;
import com.ggec.iot.testing.ai.MemorySettingsRepository;
import com.ggec.iot.testing.ai.QueueExecutor;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

/**
 * 实时语音全链路集成单测：连上 → 激活通信路由/重采样或直通 → 蓝牙热插拔路由同步 → 下行文字/音频 → 打断(Truncate) → 挂断释放。
 */
public class RealtimeVoiceSessionTest {

    private static final String API_KEY = "sk-test-key-1234";
    private static final AiVoiceModel VOICE_MODEL = AiVoiceModel.QWEN;

    /** 16kHz/16bit 的 20ms 一帧。 */
    private static final int FRAME_BYTES = 640;

    private final ManualClock clock = new ManualClock();
    private final MemorySettingsRepository settings = new MemorySettingsRepository(
            AiFixtures.settings(null, AiFixtures.voice(VOICE_MODEL, API_KEY)));
    private final FakeAudioCapture capture = new FakeAudioCapture(16_000);
    private final FakeAudioRoutePort routePort = new FakeAudioRoutePort();
    private final FakeAudioPlayback playback = new FakeAudioPlayback();
    private final FakeRealtimeLink link = new FakeRealtimeLink();
    private final List<AiVoiceSnapshot> snapshots = new ArrayList<>();

    private RealtimeVoiceSession session;

    /** 定时器由装配根注入；测试自己建一条并在每条用例后关掉。 */
    private ScheduledExecutorService timer;

    @Before
    public void setUp() {
        timer = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "ai-voice-timer-test");
            thread.setDaemon(true);
            return thread;
        });
    }

    @After
    public void tearDown() {
        timer.shutdownNow();
    }

    private void newSession(VoiceDuplex duplex) {
        session = new RealtimeVoiceSession(settings,
                new FakeCredentialStore().withVoiceKey(VOICE_MODEL, API_KEY),
                capture, routePort, playback, link, clock, Runnable::run, timer, duplex);
    }

    @Test
    public void userTranscriptFlowsIntoSnapshot() {
        newSession(VoiceDuplex.FULL_DUPLEX);
        session.start(snapshots::add);
        link.opened();

        link.userTranscript("明天的天气如何", "user-123");
        assertEquals(1, last().turns().size());
        assertTrue(last().turns().get(0).user());
        assertEquals("明天的天气如何", last().turns().get(0).text());

        link.text("明天晴转多云");
        assertEquals(2, last().turns().size());
        assertFalse(last().turns().get(1).user());
        assertEquals("明天晴转多云", last().turns().get(1).text());
    }

    @Test
    public void lateUserTranscriptIsInsertedBeforeAssistantReply() {
        newSession(VoiceDuplex.FULL_DUPLEX);
        session.start(snapshots::add);
        link.opened();

        link.speechStopped();
        link.text("I am ChatGPT.");
        link.responseDone();
        link.userTranscript("Hello, what's your name?", "user-late-1");

        assertEquals(2, last().turns().size());
        assertTrue("用户转写虽晚到，仍应排在 AI 回答之前", last().turns().get(0).user());
        assertEquals("Hello, what's your name?", last().turns().get(0).text());
        assertFalse(last().turns().get(1).user());
        assertEquals("I am ChatGPT.", last().turns().get(1).text());
    }

    @Test
    public void opensThenListensAndUpsamples16kCaptureTo24kWireRate() {
        newSession(VoiceDuplex.HALF_DUPLEX);
        session.start(snapshots::add);

        assertEquals("start 之后先是连接中", AiVoiceSnapshot.State.CONNECTING, last().state());
        assertEquals(1, routePort.activates);
        assertEquals(1, routePort.observerCount());
        assertEquals(1, link.opens);
        assertNotNull(link.lastConfig);
        assertEquals(VOICE_MODEL.baseUrl(), link.lastConfig.baseUrl());
        assertEquals(API_KEY, link.lastConfig.apiKey());
        assertEquals(VOICE_MODEL.realtimeModel(), link.lastConfig.model());

        // 服务端会话建好，才开始采：否则握手失败时麦克风已经开着。
        assertFalse("连上之前不该开麦", capture.started());
        link.opened(24_000, 24_000);

        assertEquals(AiVoiceSnapshot.State.LISTENING, last().state());
        assertTrue("连上后才启动采集", capture.started());

        capture.emit(FakeAudioCapture.pcm(FRAME_BYTES));

        assertEquals(1, link.appended.size());
        assertEquals("16k→24k 之后字节数是 1.5 倍", FRAME_BYTES * 3 / 2, link.appended.get(0).length);
        assertEquals(Integer.valueOf(24_000), link.appendedRates.get(0));
    }

    @Test
    public void negotiated16kWireRateBypassesResamplingZeroCopy() {
        newSession(VoiceDuplex.HALF_DUPLEX);
        session.start(snapshots::add);
        link.opened(16_000, 24_000);

        byte[] frame = FakeAudioCapture.pcm(FRAME_BYTES);
        capture.emit(frame, 16_000);

        assertEquals(1, link.appended.size());
        assertEquals("16k 源直通 16k 线速率无缩放", FRAME_BYTES, link.appended.get(0).length);
        assertEquals(Integer.valueOf(16_000), link.appendedRates.get(0));
    }

    @Test
    public void assistantAudioStartsPlaybackAndEntersSpeaking() {
        newSession(VoiceDuplex.HALF_DUPLEX);
        session.start(snapshots::add);
        link.opened();

        link.audio(FakeAudioCapture.pcm(480));

        assertEquals(AiVoiceSnapshot.State.SPEAKING, last().state());
        assertEquals("下行按 24k 打开播放", 24_000, playback.sampleRateHz);
        assertEquals(1, playback.written.size());

        // 半双工：助手说话时上行闸门闭合
        capture.emit(FakeAudioCapture.pcm(FRAME_BYTES));
        assertEquals("半双工：助手说话时不得推流上行", 0, link.appended.size());

        link.audio(FakeAudioCapture.pcm(480));
        assertEquals("后续同采样率音频块直接写，不再重开通道", 2, playback.written.size());
        assertEquals(1, playback.starts);
    }

    @Test
    public void halfDuplexIgnoresSpeechStartedWhileAssistantIsSpeaking() {
        newSession(VoiceDuplex.HALF_DUPLEX);
        session.start(snapshots::add);
        link.opened();
        link.audio(FakeAudioCapture.pcm(480));
        assertEquals(AiVoiceSnapshot.State.SPEAKING, last().state());

        link.speechStarted();

        assertEquals("回声称不上插话，不许打断", AiVoiceSnapshot.State.SPEAKING, last().state());
        assertEquals(0, playback.flushes);
        assertEquals(0, link.cancels);
        assertEquals(0, link.clears);
        assertEquals(0, link.truncates);
    }

    @Test
    public void fullDuplexLetsUserBargeInAndSendsTruncate() {
        newSession(VoiceDuplex.FULL_DUPLEX);
        session.start(snapshots::add);
        link.opened();
        link.audio(FakeAudioCapture.pcm(480), "item-ai-42");
        assertEquals(AiVoiceSnapshot.State.SPEAKING, last().state());

        // 全双工播放期间上行保持开启
        capture.emit(FakeAudioCapture.pcm(FRAME_BYTES));
        assertEquals(1, link.appended.size());

        link.speechStarted();

        assertEquals("插话时先丢掉没播完的旧回答", 1, playback.flushes);
        assertEquals("同时让服务端停止生成", 1, link.cancels);
        assertEquals("服务端 VAD 检测到用户开口插话时，不可清空上行缓冲", 0, link.clears);
        assertEquals("通知服务端截断到实际已播放进度", 1, link.truncates);
        assertEquals("item-ai-42", link.truncatedItemId);
        assertEquals(10, link.truncatedAudioEndMs);
        assertEquals(AiVoiceSnapshot.State.LISTENING, last().state());
    }

    @Test
    public void interruptCancelsTheResponseTruncatesAndReturnsToListening() {
        newSession(VoiceDuplex.HALF_DUPLEX);
        session.start(snapshots::add);
        link.opened();
        link.audio(FakeAudioCapture.pcm(480), "item-ai-99");

        session.interrupt();

        assertEquals(1, link.cancels);
        assertEquals("手动打断时清空残留上行缓冲", 1, link.clears);
        assertEquals(1, link.truncates);
        assertEquals("item-ai-99", link.truncatedItemId);
        assertEquals(1, playback.flushes);
        assertEquals(AiVoiceSnapshot.State.LISTENING, last().state());

        capture.emit(FakeAudioCapture.pcm(FRAME_BYTES));
        assertEquals("打断后上行要重新打开", 1, link.appended.size());
    }

    @Test
    public void mutedStopsUplinkEvenWhileListening() {
        newSession(VoiceDuplex.HALF_DUPLEX);
        session.start(snapshots::add);
        link.opened();

        session.setMicMuted(true);

        assertEquals("静音麦克风绝不影响AI会话的LISTENING状态", AiVoiceSnapshot.State.LISTENING, last().state());
        assertTrue("快照反映真实的micMuted状态", last().micMuted());
        capture.emit(FakeAudioCapture.pcm(FRAME_BYTES));
        assertEquals("静音时一帧都不该上行", 0, link.appended.size());

        session.setMicMuted(false);
        assertFalse(last().micMuted());
        capture.emit(FakeAudioCapture.pcm(FRAME_BYTES));
        assertEquals(1, link.appended.size());
        assertEquals(AiVoiceSnapshot.State.LISTENING, last().state());
    }

    @Test
    public void preStartMuteSurvivesOpened() {
        newSession(VoiceDuplex.HALF_DUPLEX);
        session.setMicMuted(true);
        session.start(snapshots::add);
        link.opened(16_000, 24_000);

        assertTrue(last().micMuted());
        assertTrue(capture.started());

        capture.emit(FakeAudioCapture.pcm(1920), 48_000);
        assertEquals("预置静音必须在连接成功后依然拦截上行", 0, link.appended.size());

        session.setMicMuted(false);
        capture.emit(FakeAudioCapture.pcm(1920), 48_000);
        assertEquals(1, link.appended.size());
        assertEquals(FRAME_BYTES, link.appended.get(0).length);
    }

    @Test
    public void bluetoothHotPlugDuringCallUpdatesRouteAndSnapshotWithoutReopeningLink() {
        newSession(VoiceDuplex.HALF_DUPLEX);
        session.start(snapshots::add);
        link.opened(24_000, 24_000);
        assertEquals(AiAudioRouteSnapshot.speaker(), last().audioRoute());

        // 通话途中连上 HS02：路由自动切到蓝牙双向通道，WebSocket 与采集管线不断链
        routePort.setBluetoothAvailable(true, "HS02");
        assertEquals(new AiAudioRouteSnapshot(AiAudioRoute.BLUETOOTH, true, "HS02"),
                last().audioRoute());
        assertEquals(1, link.opens);
        assertEquals(0, link.closes);

        // 用户手动切换到听筒、再切回蓝牙
        session.setAudioRoute(AiAudioRoute.EARPIECE);
        assertEquals(new AiAudioRouteSnapshot(AiAudioRoute.EARPIECE, true, "HS02"),
                last().audioRoute());

        // 蓝牙断开：自动回退到扬声器
        session.setAudioRoute(AiAudioRoute.BLUETOOTH);
        routePort.setBluetoothAvailable(false, null);
        assertEquals(AiAudioRouteSnapshot.speaker(), last().audioRoute());
    }

    @Test
    public void failureIsReportedWithReasonAndReleasesRouteAndDevices() {
        newSession(VoiceDuplex.HALF_DUPLEX);
        session.start(snapshots::add);
        link.opened();

        link.fail(AiFailureKind.AUTHENTICATION, "Incorrect API key provided.");

        assertEquals(AiVoiceSnapshot.State.FAILED, last().state());
        assertNotNull(last().failure());
        assertEquals(AiFailureKind.AUTHENTICATION, last().failure().kind());
        assertEquals("Incorrect API key provided.", last().failure().getMessage());
        assertTrue("失败后要停用采集", capture.stops > 0);
        assertTrue("失败后要放开播放通道", playback.stops > 0);
        assertEquals("失败后要释放通信音频路由", 1, routePort.releases);
        assertEquals("失败后要注销路由观察者", 0, routePort.observerCount());
        assertEquals("失败后要关掉长连接", 1, link.closes);
    }

    @Test
    public void stopPublishesEndedOnceAndThenGoesSilent() {
        newSession(VoiceDuplex.HALF_DUPLEX);
        session.start(snapshots::add);
        link.opened();
        int before = snapshots.size();

        session.stop();

        assertEquals(AiVoiceSnapshot.State.ENDED, last().state());
        assertEquals("挂断只多出这一条快照", before + 1, snapshots.size());
        assertTrue(capture.stops > 0);
        assertTrue(playback.stops > 0);
        assertEquals(1, routePort.releases);
        assertEquals(0, routePort.observerCount());
        assertEquals(1, link.closes);

        int ended = snapshots.size();
        session.stop();
        link.audio(FakeAudioCapture.pcm(480));
        link.text("迟到的增量");
        link.speechStarted();
        link.fail(AiFailureKind.NETWORK, "连接断了");

        assertEquals("挂断之后一条快照都不该再有", ended, snapshots.size());
        assertEquals("链路只关一次", 1, link.closes);
        assertEquals("迟到的音频不该再上行", 0, link.appended.size());
    }

    @Test
    public void assistantTextAccumulatesIntoOneTurnThatOnlyFinishesOnResponseDone() {
        newSession(VoiceDuplex.HALF_DUPLEX);
        session.start(snapshots::add);
        link.opened();

        link.text("你");
        link.text("好");

        AiVoiceSnapshot.Turn turn = last().turns().get(0);
        assertEquals("文字是增量累积的", "你好", turn.text());
        assertFalse("没收到 response.done 之前不是定稿", turn.finalTranscript());
        assertEquals(AiVoiceSnapshot.State.THINKING, last().state());

        capture.emit(FakeAudioCapture.pcm(FRAME_BYTES));
        assertEquals("思考时上行也应关闭（半双工）", 0, link.appended.size());

        link.responseDone();

        assertTrue("response.done 才定稿", last().turns().get(0).finalTranscript());
        assertEquals(AiVoiceSnapshot.State.LISTENING, last().state());
        capture.emit(FakeAudioCapture.pcm(FRAME_BYTES));
        assertEquals("回答结束、没有音频要播，应立刻开麦", 1, link.appended.size());
    }

    @Test
    public void responseDoneWithAudioKeepsUplinkClosedUntilDrain() throws Exception {
        newSession(VoiceDuplex.HALF_DUPLEX);
        session.start(snapshots::add);
        link.opened();
        link.audio(FakeAudioCapture.pcm(24_000));   // 24k 单声道 16bit = 500ms
        assertEquals(AiVoiceSnapshot.State.SPEAKING, last().state());

        link.responseDone();

        assertEquals("生成完但还没播完，对外仍是 SPEAKING", AiVoiceSnapshot.State.SPEAKING,
                last().state());
        capture.emit(FakeAudioCapture.pcm(FRAME_BYTES));
        assertEquals("正在播，不能开麦", 0, link.appended.size());

        clock.advance(700);
        Thread.sleep(900);

        assertEquals(AiVoiceSnapshot.State.LISTENING, last().state());
        capture.emit(FakeAudioCapture.pcm(FRAME_BYTES));
        assertEquals("播完了才开麦", 1, link.appended.size());
    }

    @Test
    public void withoutAKeyItFailsBeforeTouchingTheNetwork() {
        FakeRealtimeLink untouched = new FakeRealtimeLink();
        List<AiVoiceSnapshot> events = new ArrayList<>();
        MemorySettingsRepository noKey = new MemorySettingsRepository(AiSettings.EMPTY);

        new RealtimeVoiceSession(noKey, new FakeCredentialStore(),
                capture, routePort, new FakeAudioPlayback(), untouched,
                clock, Runnable::run, timer, VoiceDuplex.HALF_DUPLEX)
                .start(events::add);

        AiVoiceSnapshot last = events.get(events.size() - 1);
        assertEquals(AiVoiceSnapshot.State.FAILED, last.state());
        assertNotNull(last.failure());
        assertEquals(AiFailureKind.VOICE_NOT_CONFIGURED, last.failure().kind());
        assertEquals("缺 Key 就不该去连一条注定被拒的连接", 0, untouched.opens);
        assertEquals(0, routePort.observerCount());
    }

    @Test
    public void switchingThePresetChangesTheConnectionTarget() {
        FakeRealtimeLink other = new FakeRealtimeLink();
        List<AiVoiceSnapshot> events = new ArrayList<>();
        MemorySettingsRepository gpt = new MemorySettingsRepository(
                AiFixtures.settings(null, AiFixtures.voice(AiVoiceModel.CHATGPT, "sk-gpt")));

        new RealtimeVoiceSession(gpt, new FakeCredentialStore()
                .withVoiceKey(AiVoiceModel.CHATGPT, "sk-gpt"),
                capture, routePort, new FakeAudioPlayback(), other,
                clock, Runnable::run, timer, VoiceDuplex.HALF_DUPLEX)
                .start(events::add);

        assertEquals(AiVoiceModel.CHATGPT.baseUrl(), other.lastConfig.baseUrl());
        assertEquals("sk-gpt", other.lastConfig.apiKey());
        assertEquals(AiVoiceModel.CHATGPT.realtimeModel(), other.lastConfig.model());
    }

    @Test
    public void setDuplexSwitchesDuplexModeInSnapshot() {
        newSession(VoiceDuplex.HALF_DUPLEX);
        session.start(snapshots::add);
        link.opened();
        assertEquals(VoiceDuplex.HALF_DUPLEX, last().duplex());

        session.setDuplex(VoiceDuplex.FULL_DUPLEX);
        assertEquals(VoiceDuplex.FULL_DUPLEX, last().duplex());

        session.setDuplex(VoiceDuplex.HALF_DUPLEX);
        assertEquals(VoiceDuplex.HALF_DUPLEX, last().duplex());
    }

    @Test
    public void preOpenedSetDuplexIsPreservedAcrossOpened() {
        newSession(VoiceDuplex.HALF_DUPLEX);

        session.start(snapshots::add);
        assertEquals(VoiceDuplex.HALF_DUPLEX, last().duplex());

        session.setDuplex(VoiceDuplex.FULL_DUPLEX);
        assertEquals(VoiceDuplex.FULL_DUPLEX, last().duplex());

        link.opened();
        assertEquals("连线打开不得覆盖用户在 CONNECTING 期间切好的模式",
                VoiceDuplex.FULL_DUPLEX, last().duplex());
        link.audio(FakeAudioCapture.pcm(480));
        capture.emit(FakeAudioCapture.pcm(FRAME_BYTES));
        assertEquals(1, link.appended.size());
    }

    @Test
    public void nativeFullDuplexOutputIdleTimerReturnsFromSpeakingToListening() throws Exception {
        newSession(VoiceDuplex.FULL_DUPLEX);
        session.start(snapshots::add);
        link.opened(24_000, 24_000, true);
        assertEquals(AiVoiceSnapshot.State.LISTENING, last().state());

        link.userTranscriptDelta("你好");
        link.userTranscriptDelta("啊");
        assertEquals("你好啊", last().turns().get(0).text());

        link.audio(FakeAudioCapture.pcmTone(480, (short) 2000));
        assertEquals(AiVoiceSnapshot.State.SPEAKING, last().state());

        Thread.sleep(1300);
        assertEquals(AiVoiceSnapshot.State.LISTENING, last().state());

        session.setMicMuted(true);
        assertEquals(List.of(Boolean.TRUE), link.remoteMutes);
    }

    @Test
    public void midCallDuplexSwitchingUpdatesBothUplinkAndSpeechInterruption() {
        newSession(VoiceDuplex.FULL_DUPLEX);
        session.start(snapshots::add);
        link.opened();

        session.setDuplex(VoiceDuplex.HALF_DUPLEX);
        link.audio(FakeAudioCapture.pcm(480));
        capture.emit(FakeAudioCapture.pcm(FRAME_BYTES));
        assertEquals(0, link.appended.size());

        link.speechStarted();
        assertEquals(AiVoiceSnapshot.State.SPEAKING, last().state());
        assertEquals(0, playback.flushes);
        assertEquals(0, link.cancels);

        session.setDuplex(VoiceDuplex.FULL_DUPLEX);
        capture.emit(FakeAudioCapture.pcm(FRAME_BYTES));
        assertEquals(1, link.appended.size());

        link.speechStarted();
        assertEquals(AiVoiceSnapshot.State.LISTENING, last().state());
        assertEquals(1, playback.flushes);
        assertEquals(1, link.cancels);
    }

    @Test
    public void thinkingTimeoutReturnsToListeningAndCancelsGeneration() throws Exception {
        QueueExecutor actor = new QueueExecutor();
        session = new RealtimeVoiceSession(settings,
                new FakeCredentialStore().withVoiceKey(VOICE_MODEL, API_KEY),
                capture, routePort, playback, link, clock, actor, timer, VoiceDuplex.HALF_DUPLEX, 40L);
        session.start(snapshots::add);
        actor.drain();
        link.opened();
        actor.drain();
        link.text("我在想");
        actor.drain();
        assertEquals(AiVoiceSnapshot.State.THINKING, last().state());

        awaitEnqueued(actor, 2_000);
        actor.drain();

        assertEquals("等不到回答要回到聆听，不能卡死在 THINKING",
                AiVoiceSnapshot.State.LISTENING, last().state());
        assertEquals("超时要让服务端停止生成", 1, link.cancels);
        assertEquals("超时要丢掉还没断句的上行", 1, link.clears);
        assertNotNull(last().failure());
        assertEquals(AiFailureKind.TIMEOUT, last().failure().kind());
        assertTrue("超时事件要留在轨迹里",
                session.trace().entries().stream().anyMatch(entry -> "Timeout".equals(entry.event())));
        assertTrue("正常处理掉的超时不是遥测失败", session.trace().failures().isEmpty());

        capture.emit(FakeAudioCapture.pcm(FRAME_BYTES));
        assertEquals("超时后必须重新开麦", 1, link.appended.size());
    }

    @Test
    public void thinkingTimeoutIsCancelledOnceTheAnswerArrives() throws Exception {
        QueueExecutor actor = new QueueExecutor();
        session = new RealtimeVoiceSession(settings,
                new FakeCredentialStore().withVoiceKey(VOICE_MODEL, API_KEY),
                capture, routePort, playback, link, clock, actor, timer, VoiceDuplex.HALF_DUPLEX, 150L);
        session.start(snapshots::add);
        actor.drain();
        link.opened();
        actor.drain();
        link.text("马上就好");
        actor.drain();
        assertEquals(AiVoiceSnapshot.State.THINKING, last().state());

        link.responseDone();
        actor.drain();
        assertEquals(AiVoiceSnapshot.State.LISTENING, last().state());

        Thread.sleep(350);
        assertEquals("回答已经到齐，过期的超时定时不许再投递", 0, actor.pending());
        assertEquals(AiVoiceSnapshot.State.LISTENING, last().state());
        assertEquals(0, link.cancels);
    }

    @Test
    public void effectFailureIsReQueuedAndTheRestOfTheBatchIsDropped() {
        QueueExecutor actor = new QueueExecutor();
        List<byte[]> written = new ArrayList<>();
        AiAudioPlayback failingPlayback = new AiAudioPlayback() {
            @Override
            public void start(int sampleRateHz) {
                throw new IllegalStateException("AudioTrack init failed");
            }

            @Override
            public void write(byte[] pcm16, String itemId, int contentIndex) {
                written.add(pcm16);
            }

            @Override
            public void flush() {
            }

            @Override
            public Heard captureHeard() {
                return null;
            }

            @Override
            public void stop() {
            }
        };
        session = new RealtimeVoiceSession(settings,
                new FakeCredentialStore().withVoiceKey(VOICE_MODEL, API_KEY),
                capture, routePort, failingPlayback, link, clock, actor, timer,
                VoiceDuplex.HALF_DUPLEX);

        session.start(snapshots::add);
        actor.drain();
        link.opened();
        actor.drain();
        assertEquals(AiVoiceSnapshot.State.LISTENING, last().state());

        link.audio(FakeAudioCapture.pcm(480));
        assertEquals(1, actor.pending());
        actor.runNext();

        assertEquals("失败事件必须重新入队，不能在 effect 循环里就地重入", 1, actor.pending());
        assertEquals("本批剩余的 PlayAudio/Publish/SetUplinkEnabled 已被丢弃，此刻不该切到 SPEAKING",
                AiVoiceSnapshot.State.LISTENING, last().state());
        assertTrue("同批后续 PlayAudio 不得执行", written.isEmpty());
        assertEquals(1, session.trace().failures().size());
        assertEquals("StartPlayback", session.trace().failures().get(0).site());
        assertEquals(AiFailureKind.UNKNOWN, session.trace().failures().get(0).failure().kind());

        actor.runNext();
        assertEquals(AiVoiceSnapshot.State.FAILED, last().state());
        assertEquals("一处失败只允许发布一次 FAILED", 1, countState(AiVoiceSnapshot.State.FAILED));
        assertEquals("失败批次里的 SPEAKING 快照必须被丢弃",
                0, countState(AiVoiceSnapshot.State.SPEAKING));
        assertEquals("失败后要关掉长连接", 1, link.closes);
        assertEquals("失败后要释放通信音频路由", 1, routePort.releases);
        assertTrue("失败后要停止采集", capture.stops > 0);
    }

    @Test
    public void restartAfterEndedIsRefusedByTheExplicitTerminalState() {
        newSession(VoiceDuplex.HALF_DUPLEX);
        session.start(snapshots::add);
        link.opened();
        session.stop();
        assertEquals(AiVoiceSnapshot.State.ENDED, last().state());
        int afterStop = snapshots.size();

        session.start(snapshots::add);

        assertEquals("挂断后不许再开链路：终态由显式状态判定", 1, link.opens);
        assertEquals("挂断后不再发布任何快照", afterStop, snapshots.size());
        assertEquals(AiVoiceSnapshot.State.ENDED, last().state());
    }

    @Test
    public void systemPromptIsForwardedAsRealtimeInstructions() {
        MemorySettingsRepository customRepo = new MemorySettingsRepository(new AiSettings(
                List.of(), null, AiFixtures.voice(VOICE_MODEL, API_KEY),
                new AiChatPreferences("请用简短的中文回答问题。", true, AiInteractionMode.VOICE)));
        session = new RealtimeVoiceSession(customRepo,
                new FakeCredentialStore().withVoiceKey(VOICE_MODEL, API_KEY),
                capture, routePort, playback, link, clock, Runnable::run, timer, VoiceDuplex.HALF_DUPLEX);

        session.start(snapshots::add);

        assertNotNull(link.lastConfig);
        assertEquals("请用简短的中文回答问题。", link.lastConfig.instructions());
    }

    @Test
    public void connectingTimeoutFailsSessionAndReleasesAudioRoute() throws Exception {
        QueueExecutor actor = new QueueExecutor();
        session = new RealtimeVoiceSession(settings,
                new FakeCredentialStore().withVoiceKey(VOICE_MODEL, API_KEY),
                capture, routePort, playback, link, clock, actor, timer,
                VoiceDuplex.HALF_DUPLEX, 40L, 15_000L);
        session.start(snapshots::add);
        actor.drain();
        assertEquals(AiVoiceSnapshot.State.CONNECTING, last().state());

        awaitEnqueued(actor, 2_000);
        actor.drain();

        assertEquals(AiVoiceSnapshot.State.FAILED, last().state());
        assertNotNull(last().failure());
        assertEquals(AiFailureKind.TIMEOUT, last().failure().kind());
        assertEquals(1, link.closes);
        assertEquals(1, routePort.releases);
        assertEquals(0, routePort.observerCount());
    }

    @Test
    public void nativeFullDuplexSnapshotMarksInterruptibleFalse() {
        newSession(VoiceDuplex.HALF_DUPLEX);
        session.start(snapshots::add);
        link.opened(24_000, 24_000, true);
        link.audio(FakeAudioCapture.pcmTone(480, (short) 2000));

        assertEquals(AiVoiceSnapshot.State.SPEAKING, last().state());
        assertFalse(last().interruptible());
    }

    private static void awaitEnqueued(QueueExecutor actor, long timeoutMs) throws Exception {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (actor.pending() == 0 && System.currentTimeMillis() < deadline) {
            Thread.sleep(5);
        }
        assertTrue("超时事件应由本类调度器投递", actor.pending() > 0);
    }

    private int countState(AiVoiceSnapshot.State state) {
        int total = 0;
        for (AiVoiceSnapshot snapshot : snapshots) {
            if (snapshot.state() == state) {
                total++;
            }
        }
        return total;
    }

    private AiVoiceSnapshot last() {
        return snapshots.get(snapshots.size() - 1);
    }
}
