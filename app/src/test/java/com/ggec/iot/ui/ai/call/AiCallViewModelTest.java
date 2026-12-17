package com.ggec.iot.ui.ai.call;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.arch.core.executor.testing.InstantTaskExecutorRule;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.model.AiFailure;
import com.ggec.iot.domain.ai.model.AiPlatformConfig;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.model.AiSettingsPersistenceStatus;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.port.AiAudioRoute;
import com.ggec.iot.domain.ai.port.AiAudioRouteSnapshot;
import com.ggec.iot.domain.ai.port.AiSettingsRepository;
import com.ggec.iot.domain.ai.port.Subscription;
import com.ggec.iot.domain.ai.usecase.LoadAiSettings;
import com.ggec.iot.domain.ai.usecase.ObserveAiSettings;
import com.ggec.iot.domain.ai.voice.AiVoiceSession;
import com.ggec.iot.domain.ai.voice.AiVoiceSnapshot;
import com.ggec.iot.domain.ai.voice.VoiceDuplex;
import com.ggec.iot.testing.ai.AiFixtures;
import com.ggec.iot.testing.ai.FakeAudioRoutePort;
import com.ggec.iot.testing.ai.MemorySettingsRepository;
import com.ggec.iot.ui.ai.call.subtitle.AiSubtitleItem;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/**
 * 通话页 ViewModel 单元测试：
 * 验证严格单向数据流、双向音频路由切换、蓝牙耳机热插拔同步、静音/双工预置透传与不可变状态投影。
 */
public class AiCallViewModelTest {

    @Rule
    public final InstantTaskExecutorRule tasks = new InstantTaskExecutorRule();

    private FakeVoiceSession fakeSession;
    private FakeTicker fakeTicker;
    private FakeAudioRoutePort routePort;
    private MemorySettingsRepository settingsRepo;
    private AiCallViewModel viewModel;

    @Before
    public void setUp() {
        fakeSession = new FakeVoiceSession();
        fakeTicker = new FakeTicker();
        routePort = new FakeAudioRoutePort();
        settingsRepo = new MemorySettingsRepository(AiSettings.EMPTY);
        viewModel = newViewModel(settingsRepo);
    }

    private AiCallViewModel newViewModel(AiSettingsRepository repo) {
        return new AiCallViewModel(
                initialDuplex -> {
                    fakeSession.initialDuplex = initialDuplex;
                    fakeSession.duplex = initialDuplex;
                    return fakeSession;
                },
                fakeTicker,
                new LoadAiSettings(repo),
                new ObserveAiSettings(repo),
                routePort);
    }

    @Test
    public void initialStateIsIdle() {
        assertFalse(viewModel.isStarted());
        AiCallUiState state = viewModel.uiState().getValue();
        assertEquals(AiCallUiState.Phase.IDLE, state.phase());
        assertEquals(R.string.ai_call_phase_idle, state.title());
        assertFalse(state.live());
        assertFalse(state.ended());
        assertEquals(AiAudioRoute.SPEAKER, state.route());
        assertFalse(state.bluetoothAvailable());
    }

    @Test
    public void startInitializesConnectingStateAndStartsSession() {
        assertFalse(viewModel.isStarted());
        viewModel.start();

        assertTrue(viewModel.isStarted());
        assertTrue(fakeSession.started);
        AiCallUiState state = viewModel.uiState().getValue();
        assertEquals(AiCallUiState.Phase.CONNECTING, state.phase());
        assertEquals(AiAudioRoute.SPEAKER, state.route());
        assertTrue(state.captionsVisible());
        assertEquals(0, state.durationSeconds());
        assertEquals(VoiceDuplex.HALF_DUPLEX, fakeSession.initialDuplex);
    }

    @Test
    public void retryStopsTheOldSessionAndStartsANewOne() {
        viewModel.start();

        viewModel.retry();

        assertTrue(fakeSession.stopped);
        assertTrue(viewModel.isStarted());
    }

    @Test
    public void hangUpTransitionsLiveCallToOffline() {
        viewModel.start();
        assertTrue(viewModel.uiState().getValue().live());

        viewModel.hangUp();

        assertFalse(viewModel.isStarted());
        assertTrue(fakeSession.stopped);
        AiCallUiState state = viewModel.uiState().getValue();
        assertEquals(AiCallUiState.Phase.OFFLINE, state.phase());
        assertEquals(R.string.ai_call_phase_ended, state.title());
        assertTrue(state.ended());
        assertFalse(state.live());
    }

    @Test
    public void duplexTogglePublishesItsHintInsteadOfLettingTheViewChooseText() {
        viewModel.start();

        viewModel.toggleDuplex();

        assertEquals(Integer.valueOf(R.string.ai_call_duplex_full_hint),
                viewModel.toasts().getValue());
    }

    @Test
    public void toggleMicMuteUpdatesSessionAndUiState() {
        viewModel.start();
        assertFalse(viewModel.uiState().getValue().micMuted());

        viewModel.toggleMicMute();
        assertTrue(fakeSession.micMuted);
        assertTrue(viewModel.uiState().getValue().micMuted());

        viewModel.toggleMicMute();
        assertFalse(fakeSession.micMuted);
        assertFalse(viewModel.uiState().getValue().micMuted());
    }

    @Test
    public void setAudioRouteInIdleStagesInPortAndUpdatesUiState() {
        // 蓝牙不可用时忽略切蓝牙请求
        viewModel.setAudioRoute(AiAudioRoute.BLUETOOTH);
        assertEquals(AiAudioRoute.SPEAKER, viewModel.uiState().getValue().route());

        // 连上 HS02 后：IDLE 自动显示蓝牙路由及设备名
        routePort.setBluetoothAvailable(true, "HS02");
        assertTrue(viewModel.uiState().getValue().bluetoothAvailable());
        assertEquals("HS02", viewModel.uiState().getValue().bluetoothDeviceName());
        assertEquals(AiAudioRoute.BLUETOOTH, viewModel.uiState().getValue().route());

        // IDLE 时切到听筒：端口已暂存，直接进通话即可沿用
        viewModel.setAudioRoute(AiAudioRoute.EARPIECE);
        assertEquals(AiAudioRoute.EARPIECE, viewModel.uiState().getValue().route());
        assertEquals(AiAudioRoute.EARPIECE, routePort.snapshot().route());

        // 蓝牙断开：IDLE 自动回退扬声器（先切回蓝牙再断开验证）
        viewModel.setAudioRoute(AiAudioRoute.BLUETOOTH);
        routePort.setBluetoothAvailable(false, null);
        assertFalse(viewModel.uiState().getValue().bluetoothAvailable());
        assertEquals(AiAudioRoute.SPEAKER, viewModel.uiState().getValue().route());
    }

    @Test
    public void setAudioRouteDuringCallDelegatesToSession() {
        routePort.setBluetoothAvailable(true, "HS02");
        viewModel.start();
        assertEquals(AiAudioRoute.BLUETOOTH, viewModel.uiState().getValue().route());

        viewModel.setAudioRoute(AiAudioRoute.EARPIECE);
        assertEquals(AiAudioRoute.EARPIECE, fakeSession.audioRoute);

        viewModel.setAudioRoute(AiAudioRoute.MUTED);
        assertEquals(AiAudioRoute.MUTED, fakeSession.audioRoute);

        viewModel.setAudioRoute(AiAudioRoute.BLUETOOTH);
        assertEquals(AiAudioRoute.BLUETOOTH, fakeSession.audioRoute);
    }

    @Test
    public void toggleCaptionsInvertsVisibility() {
        viewModel.start();
        assertTrue(viewModel.uiState().getValue().captionsVisible());

        viewModel.toggleCaptions();
        assertFalse(viewModel.uiState().getValue().captionsVisible());

        viewModel.toggleCaptions();
        assertTrue(viewModel.uiState().getValue().captionsVisible());
    }

    @Test
    public void interruptDelegatesToSession() {
        viewModel.start();
        viewModel.interrupt();
        assertTrue(fakeSession.interrupted);
    }

    @Test
    public void onSnapshotUpdatesSubtitlesAndAudioRouteInUiState() {
        viewModel.start();
        assertEquals(List.of(), viewModel.uiState().getValue().subtitleItems());

        AiAudioRouteSnapshot bt = new AiAudioRouteSnapshot(AiAudioRoute.BLUETOOTH, true, "HS02");
        List<AiVoiceSnapshot.Turn> turns = List.of(
                new AiVoiceSnapshot.Turn("1", true, "你好", true, 1000L),
                new AiVoiceSnapshot.Turn("2", false, "很高兴为你服务", false, 2000L)
        );
        AiVoiceSnapshot snapshot = new AiVoiceSnapshot(
                AiVoiceSnapshot.State.SPEAKING, turns, 0.5f, null,
                VoiceDuplex.FULL_DUPLEX, false, bt);

        fakeSession.listener.onSnapshot(snapshot);

        List<AiSubtitleItem> items = viewModel.uiState().getValue().subtitleItems();
        assertEquals(2, items.size());
        assertEquals("1", items.get(0).id());
        assertTrue(items.get(0).isUser());
        assertEquals("你好", items.get(0).text());
        assertTrue(items.get(0).isFinal());

        assertEquals("2", items.get(1).id());
        assertFalse(items.get(1).isUser());
        assertEquals("很高兴为你服务", items.get(1).text());
        assertFalse(items.get(1).isFinal());

        AiCallUiState ui = viewModel.uiState().getValue();
        assertEquals(VoiceDuplex.FULL_DUPLEX, ui.duplex());
        assertEquals(bt, ui.audioRoute());
        assertEquals("非听取阶段电平归零，与视觉阶段一致", 0f, ui.meter(), 0.0001f);
    }

    @Test
    public void listeningLevelAndSubtitlesTravelWithTheSameStateStream() {
        viewModel.start();
        AiVoiceSnapshot snapshot = new AiVoiceSnapshot(
                AiVoiceSnapshot.State.LISTENING,
                List.of(new AiVoiceSnapshot.Turn("1", true, "你好", true, 1000L)),
                0.5f, null, VoiceDuplex.FULL_DUPLEX, false);

        fakeSession.listener.onSnapshot(snapshot);

        AiCallUiState ui = viewModel.uiState().getValue();
        assertEquals(AiCallUiState.Phase.LISTENING, ui.phase());
        assertEquals(0.5f, ui.meter(), 0.0001f);
        assertEquals(1, ui.subtitleItems().size());
    }

    @Test
    public void toggleDuplexInvertsDuplexMode() {
        viewModel.start();
        assertEquals(VoiceDuplex.HALF_DUPLEX, viewModel.duplex());
        assertEquals(VoiceDuplex.HALF_DUPLEX, viewModel.uiState().getValue().duplex());

        viewModel.toggleDuplex();
        assertEquals(VoiceDuplex.FULL_DUPLEX, viewModel.duplex());
        assertEquals(VoiceDuplex.FULL_DUPLEX, fakeSession.duplex);
        assertEquals(VoiceDuplex.FULL_DUPLEX, viewModel.uiState().getValue().duplex());

        viewModel.toggleDuplex();
        assertEquals(VoiceDuplex.HALF_DUPLEX, viewModel.duplex());
        assertEquals(VoiceDuplex.HALF_DUPLEX, fakeSession.duplex);
        assertEquals(VoiceDuplex.HALF_DUPLEX, viewModel.uiState().getValue().duplex());
    }

    @Test
    public void preStartControlsForwardToCreatedSessionOnStart() {
        viewModel.setMicMuted(true);
        viewModel.setDuplex(VoiceDuplex.FULL_DUPLEX);
        viewModel.setAudioRoute(AiAudioRoute.EARPIECE);

        viewModel.start();

        assertTrue(fakeSession.micMuted);
        assertEquals(VoiceDuplex.FULL_DUPLEX, fakeSession.initialDuplex);
        assertEquals(AiAudioRoute.EARPIECE, routePort.snapshot().route());
    }

    @Test
    public void initialIdleStateAndStartedSessionReflectConfiguredFullDuplex() {
        MemorySettingsRepository fullRepo = new MemorySettingsRepository(
                AiFixtures.settings(null,
                        AiFixtures.voice(AiVoiceModel.QWEN, "sk-test")
                                .withDefaultDuplex(VoiceDuplex.FULL_DUPLEX)));
        AiCallViewModel fullVm = newViewModel(fullRepo);

        assertEquals("进入页面即展示设置中的全双工，而非先显示半双工",
                VoiceDuplex.FULL_DUPLEX, fullVm.uiState().getValue().duplex());

        fullVm.start();
        assertEquals(VoiceDuplex.FULL_DUPLEX, fullVm.uiState().getValue().duplex());
        assertEquals(VoiceDuplex.FULL_DUPLEX, fakeSession.initialDuplex);
    }

    @Test
    public void asyncSettingsLoadUpdatesIdleDuplexUnlessUserOverrodeIt() {
        CompletableFuture<AiSettings> pending = new CompletableFuture<>();
        MemorySettingsRepository backing = new MemorySettingsRepository(AiSettings.EMPTY);
        AiSettingsRepository deferredRepo = new DeferredSettingsRepository(backing, pending);
        AiCallViewModel deferredVm = newViewModel(deferredRepo);
        assertEquals(VoiceDuplex.HALF_DUPLEX, deferredVm.uiState().getValue().duplex());

        pending.complete(AiFixtures.settings(null,
                AiFixtures.voice(AiVoiceModel.QWEN, "sk-test")
                        .withDefaultDuplex(VoiceDuplex.FULL_DUPLEX)));

        assertEquals(VoiceDuplex.FULL_DUPLEX, deferredVm.uiState().getValue().duplex());

        deferredVm.setDuplex(VoiceDuplex.HALF_DUPLEX);
        backing.update(s -> s.withVoice(s.voice().withDefaultDuplex(VoiceDuplex.FULL_DUPLEX)));
        assertEquals(VoiceDuplex.HALF_DUPLEX, deferredVm.uiState().getValue().duplex());

        deferredVm.start();
        assertEquals(VoiceDuplex.HALF_DUPLEX, fakeSession.initialDuplex);
    }

    @Test
    public void queuedAsyncSnapshotPreservesMainThreadCaptionsAndDurationWithoutLostUpdates() {
        QueuingTicker queuingTicker = new QueuingTicker();
        AiCallViewModel queuedVm = new AiCallViewModel(
                initialDuplex -> {
                    fakeSession.initialDuplex = initialDuplex;
                    fakeSession.duplex = initialDuplex;
                    return fakeSession;
                },
                queuingTicker,
                new LoadAiSettings(settingsRepo),
                new ObserveAiSettings(settingsRepo),
                routePort);
        queuedVm.start();
        queuingTicker.drainPosted();

        // 后台线程推入快照后尚未切回主线程，同时主线程用户切了字幕开关
        fakeSession.listener.onSnapshot(new AiVoiceSnapshot(
                AiVoiceSnapshot.State.LISTENING,
                List.of(new AiVoiceSnapshot.Turn("1", true, "你好", true, 1000L)),
                0.4f, null, VoiceDuplex.HALF_DUPLEX, false,
                AiAudioRouteSnapshot.speaker(), false));
        queuedVm.toggleCaptions();
        assertFalse(queuedVm.uiState().getValue().captionsVisible());

        // 主线程随后消化排队的快照：不得丢失用户刚切好的 captionsVisible=false
        queuingTicker.drainPosted();
        assertFalse(queuedVm.uiState().getValue().captionsVisible());
        assertEquals(1, queuedVm.uiState().getValue().subtitleItems().size());
    }

    @Test
    public void staleSnapshotFromStoppedSessionIsIgnored() {
        QueuingTicker queuingTicker = new QueuingTicker();
        AiCallViewModel queuedVm = new AiCallViewModel(
                initialDuplex -> fakeSession,
                queuingTicker,
                new LoadAiSettings(settingsRepo),
                new ObserveAiSettings(settingsRepo),
                routePort);
        queuedVm.start();

        fakeSession.listener.onSnapshot(new AiVoiceSnapshot(
                AiVoiceSnapshot.State.SPEAKING, List.of(), 0f, null,
                VoiceDuplex.HALF_DUPLEX, false));
        queuedVm.hangUp();
        assertEquals(AiCallUiState.Phase.OFFLINE, queuedVm.uiState().getValue().phase());

        // 已挂断会话排队的旧快照不得把界面覆盖回 SPEAKING
        queuingTicker.drainPosted();
        assertEquals(AiCallUiState.Phase.OFFLINE, queuedVm.uiState().getValue().phase());
    }

    @Test
    public void interruptibleReflectsSnapshotCapability() {
        viewModel.start();
        fakeSession.listener.onSnapshot(new AiVoiceSnapshot(
                AiVoiceSnapshot.State.SPEAKING, List.of(), 0f, null,
                VoiceDuplex.FULL_DUPLEX, false, AiAudioRouteSnapshot.speaker(), false));
        assertFalse(viewModel.uiState().getValue().interruptible());

        fakeSession.listener.onSnapshot(new AiVoiceSnapshot(
                AiVoiceSnapshot.State.SPEAKING, List.of(), 0f, null,
                VoiceDuplex.HALF_DUPLEX, false, AiAudioRouteSnapshot.speaker(), true));
        assertTrue(viewModel.uiState().getValue().interruptible());
    }

    private static final class QueuingTicker implements AiCallViewModel.Ticker {
        final Deque<Runnable> posted = new ArrayDeque<>();
        Runnable scheduled;

        @Override
        public void post(@NonNull Runnable r) {
            posted.addLast(r);
        }

        @Override
        public void postDelayed(@NonNull Runnable r, long delayMs) {
            this.scheduled = r;
        }

        @Override
        public void removeCallbacks(@NonNull Runnable r) {
            if (this.scheduled == r) {
                this.scheduled = null;
            }
        }

        void drainPosted() {
            while (!posted.isEmpty()) {
                posted.removeFirst().run();
            }
        }
    }

    private static final class FakeTicker implements AiCallViewModel.Ticker {
        Runnable scheduled;

        @Override
        public void post(@NonNull Runnable r) {
            r.run();
        }

        @Override
        public void postDelayed(@NonNull Runnable r, long delayMs) {
            this.scheduled = r;
        }

        @Override
        public void removeCallbacks(@NonNull Runnable r) {
            if (this.scheduled == r) {
                this.scheduled = null;
            }
        }
    }

    private static final class FakeVoiceSession implements AiVoiceSession {
        boolean started = false;
        boolean stopped = false;
        boolean micMuted = false;
        AiAudioRoute audioRoute = AiAudioRoute.SPEAKER;
        boolean interrupted = false;
        VoiceDuplex initialDuplex;
        VoiceDuplex duplex = VoiceDuplex.defaultMode();
        Listener listener;

        @Override
        public void start(@NonNull Listener listener) {
            this.started = true;
            this.listener = listener;
        }

        @Override
        public void stop() {
            this.stopped = true;
        }

        @Override
        public void setMicMuted(boolean micMuted) {
            this.micMuted = micMuted;
        }

        @Override
        public void setAudioRoute(@NonNull AiAudioRoute route) {
            this.audioRoute = route;
        }

        @Override
        public void setDuplex(@NonNull VoiceDuplex duplex) {
            this.duplex = duplex;
        }

        @Override
        public void interrupt() {
            this.interrupted = true;
        }
    }

    private static final class DeferredSettingsRepository implements AiSettingsRepository {
        private final MemorySettingsRepository delegate;
        private final CompletableFuture<AiSettings> pending;

        DeferredSettingsRepository(MemorySettingsRepository delegate, CompletableFuture<AiSettings> pending) {
            this.delegate = delegate;
            this.pending = pending;
        }

        @Override
        public AiSettings load() {
            return delegate.load();
        }

        @Override
        public CompletableFuture<AiSettings> loadAsync() {
            return pending;
        }

        @Override
        public boolean ready() {
            return pending.isDone();
        }

        @Override
        public AiSettings update(UnaryOperator<AiSettings> change) {
            return delegate.update(change);
        }

        @Override
        public AiPlatformConfig savePlatform(AiPlatformConfig platform, String apiKey) {
            return delegate.savePlatform(platform, apiKey);
        }

        @Override
        public AiSettings saveVoiceKey(AiVoiceModel model, String apiKey) {
            return delegate.saveVoiceKey(model, apiKey);
        }

        @Override
        public Subscription observe(Consumer<AiSettings> observer) {
            return delegate.observe(observer);
        }

        @Override
        public Subscription observePersistenceStatus(Consumer<AiSettingsPersistenceStatus> observer) {
            return delegate.observePersistenceStatus(observer);
        }

        @Override
        public Subscription observePersistenceFailures(Consumer<AiFailure> observer) {
            return delegate.observePersistenceFailures(observer);
        }

        @Override
        public CompletableFuture<Void> flush() {
            return delegate.flush();
        }
    }
}
