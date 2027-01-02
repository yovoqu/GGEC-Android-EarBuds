package com.ggec.iot.ui.ai.call;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.arch.core.executor.testing.InstantTaskExecutorRule;

import com.ggec.iot.domain.ai.agent.AgentRealtimeMode;
import com.ggec.iot.domain.ai.agent.AgentRealtimeSnapshot;
import com.ggec.iot.domain.ai.agent.AgentRealtimeView;
import com.ggec.iot.domain.ai.agent.AgentTurnView;
import com.ggec.iot.domain.ai.agent.AgentUiActivity;
import com.ggec.iot.domain.ai.bot.BotVisualState;
import com.ggec.iot.domain.ai.model.AiAudioInputSource;
import com.ggec.iot.domain.ai.model.AiFailure;
import com.ggec.iot.domain.ai.model.AiPlatformConfig;
import com.ggec.iot.domain.ai.model.AiRole;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.model.AiSettingsChanges;
import com.ggec.iot.domain.ai.model.AiSettingsPersistenceStatus;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.port.AiSettingsRepository;
import com.ggec.iot.domain.ai.port.Subscription;
import com.ggec.iot.domain.ai.usecase.LoadAiSettings;
import com.ggec.iot.domain.ai.usecase.ObserveAiSettings;
import com.ggec.iot.domain.ai.voice.VoiceTurnPolicy;
import com.ggec.iot.testing.ai.FakeAgentPorts;
import com.ggec.iot.testing.ai.FakeAudioRoutePort;
import com.ggec.iot.testing.ai.MemorySecretStore;
import com.ggec.iot.testing.ai.MemorySettingsRepository;
import com.ggec.iot.ui.ai.call.subtitle.AiSubtitleItem;

import org.junit.Rule;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

public final class AiCallViewModelTest {

    @Rule
    public final InstantTaskExecutorRule tasks = new InstantTaskExecutorRule();

    private static final AiCallViewModel.Ticker SYNC_TICKER = new AiCallViewModel.Ticker() {
        @Override
        public void post(@NonNull Runnable r) {
            r.run();
        }

        @Override
        public void postDelayed(@NonNull Runnable r, long delayMs) {
        }

        @Override
        public void removeCallbacks(@NonNull Runnable r) {
        }
    };

    @Test
    public void startAttachesAndDetachUiPreservesSessionWhileHangUpTerminates() {
        FakeAgentPorts ports = new FakeAgentPorts();
        ports.setExternalAudioAvailable(true);
        MemorySettingsRepository repo = new MemorySettingsRepository(AiSettings.EMPTY, new MemorySecretStore());
        AiCallViewModel vm = new AiCallViewModel(
                ports, SYNC_TICKER, new LoadAiSettings(repo), new ObserveAiSettings(repo), new FakeAudioRoutePort());

        vm.start();
        assertTrue(vm.isStarted());
        assertTrue(ports.log.stream().anyMatch(s -> s.startsWith("openOrAttachVoiceCall:")));

        // 中间若收到唤醒态变化引发的 rt == null 预连接快照，必须保持 CONNECTING 而不能抢跑结束
        ports.setRealtimeSnapshot(new AgentRealtimeSnapshot(true, true, AgentUiActivity.WAKING, null, 0L));
        assertEquals(AiCallUiState.Phase.CONNECTING, vm.uiState().getValue().phase());
        assertTrue(vm.isStarted());

        AgentRealtimeView listening = new AgentRealtimeView(
                "rt-1", "agent.companion", AgentRealtimeMode.INTERACTIVE_CALL,
                AgentUiActivity.LISTENING, BotVisualState.LISTENING,
                true, true, false, "qwen3.8-omni-flash-realtime", null,
                VoiceTurnPolicy.BARGE_IN, false, false, false, false,
                0.65f, null, null, List.of(), null, null, System.currentTimeMillis(), null);
        ports.setRealtimeSnapshot(new AgentRealtimeSnapshot(true, true, listening, 1L));
        assertEquals(AiCallUiState.Phase.LISTENING, vm.uiState().getValue().phase());
        assertEquals(0.65f, vm.uiState().getValue().meter(), 0.01f);

        vm.setInputSource(AiAudioInputSource.PHONE_MIC);
        assertTrue(ports.log.contains("setAudioInputSource:PHONE_MIC"));

        vm.toggleTurnPolicy();
        assertEquals(AiCallViewModel.Notice.TURN_POLICY_TURN_BY_TURN, vm.notices().getValue());

        vm.beginInstantMessage();
        vm.commitInstantMessage();
        vm.cancelInstantMessage();
        assertTrue(ports.log.contains("beginInstantMessage"));
        assertTrue(ports.log.contains("commitInstantMessage"));
        assertTrue(ports.log.contains("cancelInstantMessage"));

        vm.detachUi();
        assertFalse(vm.isStarted());
        assertTrue(ports.log.contains("releaseVoiceCallUi"));
        assertFalse(ports.log.contains("hangUpVoiceCall"));

        vm.start();
        vm.hangUp();
        assertTrue(ports.log.contains("hangUpVoiceCall"));
        assertEquals(AiCallUiState.Phase.ENDED, vm.uiState().getValue().phase());
        assertEquals(AiCallUiState.Action.NONE, vm.uiState().getValue().action());
    }

    @Test
    public void observesExternalPhysicalKeySessionEvenWhenIdle() {
        FakeAgentPorts ports = new FakeAgentPorts();
        MemorySettingsRepository repo = new MemorySettingsRepository(AiSettings.EMPTY, new MemorySecretStore());
        AiCallViewModel vm = new AiCallViewModel(
                ports, SYNC_TICKER, new LoadAiSettings(repo), new ObserveAiSettings(repo), new FakeAudioRoutePort());

        assertFalse(vm.isStarted());
        AgentRealtimeView external = new AgentRealtimeView(
                "rt-ext", "agent.companion", AgentRealtimeMode.SINGLE_TURN_QA,
                AgentUiActivity.LISTENING, BotVisualState.LISTENING,
                true, true, false, "qwen3.8-omni-flash-realtime", null,
                VoiceTurnPolicy.TURN_BY_TURN, false, false, true, false,
                0.4f, null, null, List.of(), null, null, System.currentTimeMillis(), null);
        ports.setRealtimeSnapshot(new AgentRealtimeSnapshot(true, true, external, 1L));

        assertTrue(vm.isStarted());
        assertEquals(AiCallUiState.Phase.LISTENING, vm.uiState().getValue().phase());
    }

    @Test
    public void hangUpKeepsIdleForPhysicalWakeupAndTimerWaitsUntilCloudConnected() {
        int[] delayedCount = {0};
        AiCallViewModel.Ticker countingTicker = new AiCallViewModel.Ticker() {
            @Override
            public void post(@NonNull Runnable r) {
                r.run();
            }

            @Override
            public void postDelayed(@NonNull Runnable r, long delayMs) {
                delayedCount[0]++;
            }

            @Override
            public void removeCallbacks(@NonNull Runnable r) {
            }
        };
        FakeAgentPorts ports = new FakeAgentPorts();
        MemorySettingsRepository repo = new MemorySettingsRepository(AiSettings.EMPTY, new MemorySecretStore());
        AiCallViewModel vm = new AiCallViewModel(
                ports, countingTicker, new LoadAiSettings(repo), new ObserveAiSettings(repo), new FakeAudioRoutePort());

        vm.start();
        assertEquals("CONNECTING 阶段尚未建连不得启动计时器", 0, delayedCount[0]);

        AgentRealtimeView connecting = new AgentRealtimeView(
                "rt-1", "agent.companion", AgentRealtimeMode.INTERACTIVE_CALL,
                AgentUiActivity.CONNECTING, BotVisualState.CONNECTING,
                true, false, false, "gpt-realtime", null,
                VoiceTurnPolicy.BARGE_IN, false, false, false, false,
                0f, null, null, List.of(), null, null, System.currentTimeMillis(), null);
        ports.setRealtimeSnapshot(new AgentRealtimeSnapshot(true, true, connecting, 1L));
        assertEquals("cloudConnected=false 期间计时器必须保持停止", 0, delayedCount[0]);

        AgentRealtimeView connected = new AgentRealtimeView(
                "rt-1", "agent.companion", AgentRealtimeMode.INTERACTIVE_CALL,
                AgentUiActivity.LISTENING, BotVisualState.LISTENING,
                true, true, false, "gpt-realtime", null,
                VoiceTurnPolicy.BARGE_IN, false, false, false, false,
                0.2f, null, null, List.of(), null, null, System.currentTimeMillis(), null);
        ports.setRealtimeSnapshot(new AgentRealtimeSnapshot(true, true, connected, 2L));
        assertTrue("云端建连且非 PAUSED 后计时器启动", delayedCount[0] > 0);

        // 挂断后回到 IDLE，后续外部物理按键唤醒必须仍可自动接管显示
        vm.hangUp();
        assertEquals(AiCallUiState.Phase.ENDED, vm.uiState().getValue().phase());
        AgentRealtimeView reawakened = new AgentRealtimeView(
                "rt-2", "agent.companion", AgentRealtimeMode.SINGLE_TURN_QA,
                AgentUiActivity.LISTENING, BotVisualState.LISTENING,
                true, true, false, "gpt-realtime", null,
                VoiceTurnPolicy.TURN_BY_TURN, false, false, true, false,
                0.3f, null, null, List.of(), null, null, System.currentTimeMillis(), null);
        ports.setRealtimeSnapshot(new AgentRealtimeSnapshot(true, true, reawakened, 3L));
        assertTrue(vm.isStarted());
        assertEquals(AiCallUiState.Phase.LISTENING, vm.uiState().getValue().phase());
    }

    @Test
    public void coldStartLateSettingsHydrationSyncsTurnPolicyAndPreservesAlreadyLiveAndMemoizesSubtitles() {
        CompletableFuture<AiSettings> deferredLoad = new CompletableFuture<>();
        AiSettingsRepository deferredRepo = new AiSettingsRepository() {
            @Override public AiSettings load() { return AiSettings.EMPTY; }
            @Override public CompletableFuture<AiSettings> loadAsync() { return deferredLoad; }
            @Override public boolean ready() { return false; }
            @Override public AiSettings update(UnaryOperator<AiSettings> change) { return AiSettings.EMPTY; }
            @Override public AiPlatformConfig savePlatform(AiPlatformConfig platform, String apiKey) { return platform; }
            @Override public AiSettings saveVoiceKey(AiVoiceModel model, String apiKey) { return AiSettings.EMPTY; }
            @Override public Subscription observe(Consumer<AiSettings> observer) { return () -> {}; }
            @Override public Subscription observePersistenceStatus(Consumer<AiSettingsPersistenceStatus> observer) { return () -> {}; }
            @Override public Subscription observePersistenceFailures(Consumer<AiFailure> observer) { return () -> {}; }
            @Override public CompletableFuture<Void> flush() { return CompletableFuture.completedFuture(null); }
        };

        FakeAgentPorts ports = new FakeAgentPorts();
        AiCallViewModel vm = new AiCallViewModel(
                ports, SYNC_TICKER, new LoadAiSettings(deferredRepo), new ObserveAiSettings(deferredRepo), new FakeAudioRoutePort());

        // 1. Cold-start: start() called before async settings finishes -> starts with default BARGE_IN
        vm.start();
        assertTrue(ports.log.contains("openOrAttachVoiceCall:BARGE_IN"));

        // Persisted TURN_BY_TURN arrives while still CONNECTING_ATTACHED -> syncs turn policy
        AiSettings persistedTurnByTurn = AiSettingsChanges.voiceTurnPolicy(VoiceTurnPolicy.TURN_BY_TURN)
                .apply(AiSettings.EMPTY);
        deferredLoad.complete(persistedTurnByTurn);
        assertEquals(VoiceTurnPolicy.TURN_BY_TURN, vm.uiState().getValue().turnPolicy());
        assertTrue(ports.log.contains("setVoiceTurnPolicy:TURN_BY_TURN"));

        // 2. Repeated 80ms audio-level ticks with same turns reference reuse exact List<AiSubtitleItem> reference
        List<AgentTurnView> sharedTurns = List.of(
                new AgentTurnView("u1", AiRole.USER, true, "你好", true, null, null, null));
        AgentRealtimeView tick1 = new AgentRealtimeView(
                "rt-1", "agent.companion", AgentRealtimeMode.INTERACTIVE_CALL,
                AgentUiActivity.LISTENING, BotVisualState.LISTENING,
                true, true, false, "Qwen", null, VoiceTurnPolicy.TURN_BY_TURN,
                false, false, false, false, 0.25f, null, null, sharedTurns,
                null, null, System.currentTimeMillis(), null);
        ports.setRealtimeSnapshot(new AgentRealtimeSnapshot(true, true, tick1, 1L));
        List<AiSubtitleItem> firstItems = vm.uiState().getValue().subtitleItems();

        AgentRealtimeView tick2 = new AgentRealtimeView(
                "rt-1", "agent.companion", AgentRealtimeMode.INTERACTIVE_CALL,
                AgentUiActivity.LISTENING, BotVisualState.LISTENING,
                true, true, false, "Qwen", null, VoiceTurnPolicy.TURN_BY_TURN,
                false, false, false, false, 0.72f, null, null, sharedTurns,
                null, null, tick1.startedAtMs(), null);
        ports.setRealtimeSnapshot(new AgentRealtimeSnapshot(true, true, tick2, 2L));
        assertSame(firstItems, vm.uiState().getValue().subtitleItems());

        // 3. When alreadyLive == true, start() passes existing.turnPolicy() instead of stale current.turnPolicy()
        FakeAgentPorts livePorts = new FakeAgentPorts();
        AgentRealtimeView runningTurnByTurn = new AgentRealtimeView(
                "rt-live", "agent.companion", AgentRealtimeMode.INTERACTIVE_CALL,
                AgentUiActivity.LISTENING, BotVisualState.LISTENING,
                true, true, false, "Qwen", null, VoiceTurnPolicy.TURN_BY_TURN,
                false, false, false, false, 0.1f, null, null, List.of(),
                null, null, System.currentTimeMillis(), null);
        livePorts.setRealtimeSnapshot(new AgentRealtimeSnapshot(true, true, runningTurnByTurn, 1L));

        CompletableFuture<AiSettings> neverLoaded = new CompletableFuture<>();
        AiSettingsRepository emptyRepo = new AiSettingsRepository() {
            @Override public AiSettings load() { return AiSettings.EMPTY; }
            @Override public CompletableFuture<AiSettings> loadAsync() { return neverLoaded; }
            @Override public boolean ready() { return false; }
            @Override public AiSettings update(UnaryOperator<AiSettings> change) { return AiSettings.EMPTY; }
            @Override public AiPlatformConfig savePlatform(AiPlatformConfig platform, String apiKey) { return platform; }
            @Override public AiSettings saveVoiceKey(AiVoiceModel model, String apiKey) { return AiSettings.EMPTY; }
            @Override public Subscription observe(Consumer<AiSettings> observer) { return () -> {}; }
            @Override public Subscription observePersistenceStatus(Consumer<AiSettingsPersistenceStatus> observer) { return () -> {}; }
            @Override public Subscription observePersistenceFailures(Consumer<AiFailure> observer) { return () -> {}; }
            @Override public CompletableFuture<Void> flush() { return CompletableFuture.completedFuture(null); }
        };
        List<Runnable> queued = new ArrayList<>();
        AiCallViewModel.Ticker queuedTicker = new AiCallViewModel.Ticker() {
            @Override public void post(@NonNull Runnable r) { queued.add(r); }
            @Override public void postDelayed(@NonNull Runnable r, long delayMs) {}
            @Override public void removeCallbacks(@NonNull Runnable r) {}
        };
        // Constructor queues initial observeRealtime post; start() runs before queued snapshot drains
        AiCallViewModel freshAttachVm = new AiCallViewModel(
                livePorts, queuedTicker, new LoadAiSettings(emptyRepo), new ObserveAiSettings(emptyRepo), new FakeAudioRoutePort());
        freshAttachVm.start();
        assertTrue(livePorts.log.contains("openOrAttachVoiceCall:TURN_BY_TURN"));
        assertFalse(livePorts.log.contains("openOrAttachVoiceCall:BARGE_IN"));

        // 4. If user explicitly sets turnPolicy before async settings load completes, hydration must NOT overwrite it
        CompletableFuture<AiSettings> userRaceLoad = new CompletableFuture<>();
        AiSettingsRepository userRaceRepo = new AiSettingsRepository() {
            @Override public AiSettings load() { return AiSettings.EMPTY; }
            @Override public CompletableFuture<AiSettings> loadAsync() { return userRaceLoad; }
            @Override public boolean ready() { return false; }
            @Override public AiSettings update(UnaryOperator<AiSettings> change) { return AiSettings.EMPTY; }
            @Override public AiPlatformConfig savePlatform(AiPlatformConfig platform, String apiKey) { return platform; }
            @Override public AiSettings saveVoiceKey(AiVoiceModel model, String apiKey) { return AiSettings.EMPTY; }
            @Override public Subscription observe(Consumer<AiSettings> observer) { return () -> {}; }
            @Override public Subscription observePersistenceStatus(Consumer<AiSettingsPersistenceStatus> observer) { return () -> {}; }
            @Override public Subscription observePersistenceFailures(Consumer<AiFailure> observer) { return () -> {}; }
            @Override public CompletableFuture<Void> flush() { return CompletableFuture.completedFuture(null); }
        };
        FakeAgentPorts userRacePorts = new FakeAgentPorts();
        AiCallViewModel userRaceVm = new AiCallViewModel(
                userRacePorts, SYNC_TICKER, new LoadAiSettings(userRaceRepo), new ObserveAiSettings(userRaceRepo), new FakeAudioRoutePort());
        userRaceVm.start();
        userRaceVm.setTurnPolicy(VoiceTurnPolicy.BARGE_IN);
        userRacePorts.log.clear();
        userRaceLoad.complete(persistedTurnByTurn);
        assertEquals(VoiceTurnPolicy.BARGE_IN, userRaceVm.uiState().getValue().turnPolicy());
        assertFalse(userRacePorts.log.contains("setVoiceTurnPolicy:TURN_BY_TURN"));
    }
}
