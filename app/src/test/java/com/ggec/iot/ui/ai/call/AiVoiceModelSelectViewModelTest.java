package com.ggec.iot.ui.ai.call;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.arch.core.executor.testing.InstantTaskExecutorRule;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.model.AiMessageTiming;
import com.ggec.iot.domain.ai.model.AiProcessDisplayMode;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.usecase.LoadAiSettings;
import com.ggec.iot.domain.ai.usecase.ObserveAiSettings;
import com.ggec.iot.domain.ai.usecase.SaveAiSettings;
import com.ggec.iot.domain.ai.voice.VoiceTurnPolicy;
import com.ggec.iot.testing.ai.FakeAgentPorts;
import com.ggec.iot.testing.ai.MemorySecretStore;
import com.ggec.iot.testing.ai.MemorySettingsRepository;

import org.junit.Rule;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public final class AiVoiceModelSelectViewModelTest {

    @Rule
    public final InstantTaskExecutorRule tasks = new InstantTaskExecutorRule();

    @Test
    public void loadsSingleSourceActiveModelAndTurnPolicyFromSettingsRepository() {
        AiSettings initial = AiSettings.EMPTY.withVoice(
                AiSettings.EMPTY.voice()
                        .withModel(AiVoiceModel.QWEN)
                        .withTurnPolicy(VoiceTurnPolicy.TURN_BY_TURN));
        MemorySettingsRepository repository = new MemorySettingsRepository(initial, new MemorySecretStore());
        FakeAgentPorts ports = new FakeAgentPorts();

        AiVoiceModelSelectViewModel viewModel = new AiVoiceModelSelectViewModel(
                new LoadAiSettings(repository),
                new ObserveAiSettings(repository),
                new SaveAiSettings(repository),
                ports);

        viewModel.start();

        AiVoiceModelSelectUiState state = viewModel.uiState().getValue();
        assertTrue(state != null && state.loaded());
        assertEquals("qwen", state.activeModelId());
        assertEquals("Qwen", state.activeModelName());
        assertEquals(2, state.voiceOptions().size());
        assertFalse(state.voiceOptions().get(0).current());
        assertTrue(state.voiceOptions().get(1).current());
        assertEquals(VoiceTurnPolicy.TURN_BY_TURN.id(), state.turnPolicyId());
        assertEquals(2, state.turnPolicyOptions().size());
        assertFalse(state.turnPolicyOptions().get(0).current());
        assertTrue(state.turnPolicyOptions().get(1).current());

        viewModel.selectVoiceModel(AiVoiceModel.CHATGPT.id());
        assertEquals(AiVoiceModel.CHATGPT, repository.load().voice().model());
        assertEquals("chatgpt", viewModel.uiState().getValue().activeModelId());
    }

    @Test
    public void selectingTurnPolicyPersistsThroughSingleSource() {
        MemorySettingsRepository repository = new MemorySettingsRepository(AiSettings.EMPTY, new MemorySecretStore());
        FakeAgentPorts ports = new FakeAgentPorts();
        AiVoiceModelSelectViewModel viewModel = new AiVoiceModelSelectViewModel(
                new LoadAiSettings(repository),
                new ObserveAiSettings(repository),
                new SaveAiSettings(repository),
                ports,
                ports);
        viewModel.start();

        assertEquals(VoiceTurnPolicy.BARGE_IN.id(), viewModel.uiState().getValue().turnPolicyId());

        viewModel.selectTurnPolicy(VoiceTurnPolicy.TURN_BY_TURN.id());
        assertEquals(VoiceTurnPolicy.TURN_BY_TURN, repository.load().voice().turnPolicy());
        assertEquals(VoiceTurnPolicy.TURN_BY_TURN.id(), viewModel.uiState().getValue().turnPolicyId());
        assertTrue(ports.log.contains("setVoiceTurnPolicy:TURN_BY_TURN"));

        viewModel.selectTurnPolicy("alien_mode");
        assertEquals(VoiceTurnPolicy.TURN_BY_TURN, repository.load().voice().turnPolicy());
        assertEquals(Integer.valueOf(R.string.ai_settings_value_invalid), viewModel.toasts().getValue());
    }

    @Test
    public void deviceControlSectionIsDeclarativelyMountedOnlyWhenEndpointSupportsAiSwitch() {
        MemorySettingsRepository repository = new MemorySettingsRepository(AiSettings.EMPTY, new MemorySecretStore());
        FakeAgentPorts ports = new FakeAgentPorts();
        AiVoiceModelSelectViewModel viewModel = new AiVoiceModelSelectViewModel(
                new LoadAiSettings(repository),
                new ObserveAiSettings(repository),
                new SaveAiSettings(repository),
                ports);
        List<Boolean> openEvents = new ArrayList<>();
        viewModel.openCall().observeForever(openEvents::add);
        viewModel.start();

        assertFalse("start() 不得重复下发 refreshGlobalEnable", ports.log.contains("refreshGlobalEnable"));
        viewModel.refreshDeviceCapabilities();
        assertTrue("refreshDeviceCapabilities() 必须刷新设备开关状态", ports.log.contains("refreshGlobalEnable"));
        // 未连接支持 AI 开关的设备（如普通耳机或纯手机）时，设备控制分区不渲染，统一对话入口保持可用
        assertEquals(null, viewModel.uiState().getValue().deviceControl());
        viewModel.enterAiChat();
        assertEquals(List.of(Boolean.TRUE), openEvents);

        // 连接具备设备端 AI 开关能力的终端（如 AI 吊坠）后，响应声明式渲染设备控制分区
        ports.setDeviceAiSwitchAvailable(true);
        assertTrue(viewModel.uiState().getValue().deviceControl() != null);
        assertTrue(viewModel.uiState().getValue().deviceControl().aiEnabled());

        viewModel.setAiEnabled(false);
        assertFalse(ports.isGlobalEnabled());
        assertFalse(viewModel.uiState().getValue().deviceControl().aiEnabled());

        // 终端断连后，设备控制分区自动卸载
        ports.setDeviceAiSwitchAvailable(false);
        assertEquals(null, viewModel.uiState().getValue().deviceControl());
    }

    @Test
    public void messageTimingDefaultsByDeviceProfileAndPersistsSelection() {
        MemorySettingsRepository repository = new MemorySettingsRepository(AiSettings.EMPTY, new MemorySecretStore());
        FakeAgentPorts ports = new FakeAgentPorts();
        AiVoiceModelSelectViewModel viewModel = new AiVoiceModelSelectViewModel(
                new LoadAiSettings(repository),
                new ObserveAiSettings(repository),
                new SaveAiSettings(repository),
                ports,
                ports);
        viewModel.start();

        // 耳机 / 手机默认「实时对话」
        assertEquals(AiMessageTiming.REALTIME_CONVERSATION.id(), viewModel.uiState().getValue().messageTimingId());
        assertEquals(3, viewModel.uiState().getValue().messageTimingOptions().size());

        // 连接穿戴陪伴终端（如 AI 吊坠）后自动投影为默认「触摸时」
        ports.setDeviceAiSwitchAvailable(true);
        assertEquals(AiMessageTiming.ON_TOUCH.id(), viewModel.uiState().getValue().messageTimingId());

        // 用户手动切为「主动陪伴」，持久化到穿戴终端配置，不破坏耳机默认配置
        viewModel.selectMessageTiming(AiMessageTiming.PROACTIVE_COMPANION.id());
        assertEquals(AiMessageTiming.PROACTIVE_COMPANION, repository.load().voice().wearableMessageTiming());
        assertEquals(AiMessageTiming.REALTIME_CONVERSATION, repository.load().voice().audioDeviceMessageTiming());
        assertEquals(AiMessageTiming.PROACTIVE_COMPANION.id(), viewModel.uiState().getValue().messageTimingId());

        // 断开穿戴终端回到耳机默认，依然保持「实时对话」
        ports.setDeviceAiSwitchAvailable(false);
        assertEquals(AiMessageTiming.REALTIME_CONVERSATION.id(), viewModel.uiState().getValue().messageTimingId());
    }

    @Test
    public void processDisplayModeDefaultsToDefaultAndPersistsDetailedSelection() {
        MemorySettingsRepository repository = new MemorySettingsRepository(AiSettings.EMPTY, new MemorySecretStore());
        FakeAgentPorts ports = new FakeAgentPorts();
        AiVoiceModelSelectViewModel viewModel = new AiVoiceModelSelectViewModel(
                new LoadAiSettings(repository),
                new ObserveAiSettings(repository),
                new SaveAiSettings(repository),
                ports,
                ports);
        viewModel.start();

        assertEquals(AiProcessDisplayMode.DEFAULT.id(), viewModel.uiState().getValue().processDisplayId());
        assertEquals(2, viewModel.uiState().getValue().processDisplayOptions().size());
        assertTrue(viewModel.uiState().getValue().processDisplayOptions().get(0).current());

        viewModel.selectProcessDisplayMode(AiProcessDisplayMode.DETAILED.id());
        assertEquals(AiProcessDisplayMode.DETAILED, repository.load().preferences().processDisplayMode());
        assertEquals(AiProcessDisplayMode.DETAILED.id(), viewModel.uiState().getValue().processDisplayId());
        assertTrue(viewModel.uiState().getValue().processDisplayOptions().get(1).current());

        viewModel.selectProcessDisplayMode("invalid_mode");
        assertEquals(AiProcessDisplayMode.DETAILED, repository.load().preferences().processDisplayMode());
        assertEquals(Integer.valueOf(R.string.ai_settings_value_invalid), viewModel.toasts().getValue());
    }
}
