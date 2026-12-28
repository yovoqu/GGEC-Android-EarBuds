package com.ggec.iot.ui.ai.call;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.arch.core.executor.testing.InstantTaskExecutorRule;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.usecase.LoadAiSettings;
import com.ggec.iot.domain.ai.usecase.ObserveAiSettings;
import com.ggec.iot.domain.ai.usecase.SaveAiSettings;
import com.ggec.iot.domain.ai.voice.VoiceDuplex;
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
    public void loadsSingleSourceActiveModelAndDuplexFromSettingsRepository() {
        AiSettings initial = AiSettings.EMPTY.withVoice(
                AiSettings.EMPTY.voice()
                        .withModel(AiVoiceModel.QWEN)
                        .withDefaultDuplex(VoiceDuplex.HALF_DUPLEX));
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
        assertEquals(VoiceDuplex.HALF_DUPLEX.id(), state.defaultDuplexId());
        assertEquals(2, state.duplexOptions().size());
        assertFalse(state.duplexOptions().get(0).current());
        assertTrue(state.duplexOptions().get(1).current());

        viewModel.selectVoiceModel(AiVoiceModel.CHATGPT.id());
        assertEquals(AiVoiceModel.CHATGPT, repository.load().voice().model());
        assertEquals("chatgpt", viewModel.uiState().getValue().activeModelId());
    }

    @Test
    public void selectingDefaultDuplexPersistsThroughSingleSource() {
        MemorySettingsRepository repository = new MemorySettingsRepository(AiSettings.EMPTY, new MemorySecretStore());
        FakeAgentPorts ports = new FakeAgentPorts();
        AiVoiceModelSelectViewModel viewModel = new AiVoiceModelSelectViewModel(
                new LoadAiSettings(repository),
                new ObserveAiSettings(repository),
                new SaveAiSettings(repository),
                ports);
        viewModel.start();

        assertEquals(VoiceDuplex.FULL_DUPLEX.id(), viewModel.uiState().getValue().defaultDuplexId());

        viewModel.selectDefaultDuplex(VoiceDuplex.HALF_DUPLEX.id());
        assertEquals(VoiceDuplex.HALF_DUPLEX, repository.load().voice().defaultDuplex());
        assertEquals(VoiceDuplex.HALF_DUPLEX.id(), viewModel.uiState().getValue().defaultDuplexId());

        viewModel.selectDefaultDuplex("alien_mode");
        assertEquals(VoiceDuplex.HALF_DUPLEX, repository.load().voice().defaultDuplex());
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

        assertTrue(ports.log.contains("refreshGlobalEnable"));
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
}
