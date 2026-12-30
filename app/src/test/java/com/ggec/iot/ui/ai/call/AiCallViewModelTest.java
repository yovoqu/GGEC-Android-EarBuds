package com.ggec.iot.ui.ai.call;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.arch.core.executor.testing.InstantTaskExecutorRule;

import com.ggec.iot.domain.ai.agent.AgentRealtimeMode;
import com.ggec.iot.domain.ai.agent.AgentRealtimeSnapshot;
import com.ggec.iot.domain.ai.agent.AgentRealtimeView;
import com.ggec.iot.domain.ai.agent.AgentUiActivity;
import com.ggec.iot.domain.ai.bot.BotVisualState;
import com.ggec.iot.domain.ai.model.AiAudioInputSource;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.usecase.LoadAiSettings;
import com.ggec.iot.domain.ai.usecase.ObserveAiSettings;
import com.ggec.iot.domain.ai.voice.VoiceDuplex;
import com.ggec.iot.testing.ai.FakeAgentPorts;
import com.ggec.iot.testing.ai.FakeAudioRoutePort;
import com.ggec.iot.testing.ai.MemorySecretStore;
import com.ggec.iot.testing.ai.MemorySettingsRepository;

import org.junit.Rule;
import org.junit.Test;

import java.util.List;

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
                "rt-1", "agent.yobot", AgentRealtimeMode.INTERACTIVE_CALL,
                AgentUiActivity.LISTENING, BotVisualState.LISTENING,
                true, true, false, "qwen3.8-omni-flash-realtime", null,
                VoiceDuplex.FULL_DUPLEX, false, false, false, false,
                0.65f, null, null, List.of(), null, null, System.currentTimeMillis(), null);
        ports.setRealtimeSnapshot(new AgentRealtimeSnapshot(true, true, listening, 1L));
        assertEquals(AiCallUiState.Phase.LISTENING, vm.uiState().getValue().phase());
        assertEquals(0.65f, vm.uiState().getValue().meter(), 0.01f);

        vm.setInputSource(AiAudioInputSource.PHONE_MIC);
        assertTrue(ports.log.contains("setAudioInputSource:PHONE_MIC"));

        vm.toggleDuplex();
        assertEquals(AiCallViewModel.Notice.DUPLEX_HALF, vm.notices().getValue());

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
                "rt-ext", "agent.yobot", AgentRealtimeMode.SINGLE_TURN_QA,
                AgentUiActivity.LISTENING, BotVisualState.LISTENING,
                true, true, false, "qwen3.8-omni-flash-realtime", null,
                VoiceDuplex.HALF_DUPLEX, false, false, true, false,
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
                "rt-1", "agent.yobot", AgentRealtimeMode.INTERACTIVE_CALL,
                AgentUiActivity.CONNECTING, BotVisualState.CONNECTING,
                true, false, false, "gpt-realtime", null,
                VoiceDuplex.FULL_DUPLEX, false, false, false, false,
                0f, null, null, List.of(), null, null, System.currentTimeMillis(), null);
        ports.setRealtimeSnapshot(new AgentRealtimeSnapshot(true, true, connecting, 1L));
        assertEquals("cloudConnected=false 期间计时器必须保持停止", 0, delayedCount[0]);

        AgentRealtimeView connected = new AgentRealtimeView(
                "rt-1", "agent.yobot", AgentRealtimeMode.INTERACTIVE_CALL,
                AgentUiActivity.LISTENING, BotVisualState.LISTENING,
                true, true, false, "gpt-realtime", null,
                VoiceDuplex.FULL_DUPLEX, false, false, false, false,
                0.2f, null, null, List.of(), null, null, System.currentTimeMillis(), null);
        ports.setRealtimeSnapshot(new AgentRealtimeSnapshot(true, true, connected, 2L));
        assertTrue("云端建连且非 PAUSED 后计时器启动", delayedCount[0] > 0);

        // 挂断后回到 IDLE，后续外部物理按键唤醒必须仍可自动接管显示
        vm.hangUp();
        assertEquals(AiCallUiState.Phase.ENDED, vm.uiState().getValue().phase());
        AgentRealtimeView reawakened = new AgentRealtimeView(
                "rt-2", "agent.yobot", AgentRealtimeMode.SINGLE_TURN_QA,
                AgentUiActivity.LISTENING, BotVisualState.LISTENING,
                true, true, false, "gpt-realtime", null,
                VoiceDuplex.HALF_DUPLEX, false, false, true, false,
                0.3f, null, null, List.of(), null, null, System.currentTimeMillis(), null);
        ports.setRealtimeSnapshot(new AgentRealtimeSnapshot(true, true, reawakened, 3L));
        assertTrue(vm.isStarted());
        assertEquals(AiCallUiState.Phase.LISTENING, vm.uiState().getValue().phase());
    }
}
