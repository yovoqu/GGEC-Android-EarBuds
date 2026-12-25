package com.ggec.iot.ui.ai.call;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.arch.core.executor.testing.InstantTaskExecutorRule;

import com.ggec.iot.domain.ai.agent.AgentModelOption;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.usecase.LoadAiSettings;
import com.ggec.iot.domain.ai.usecase.ObserveAiSettings;
import com.ggec.iot.domain.ai.usecase.SaveAiSettings;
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
    public void loadsDynamicCompatibleModelsFromAgentControlPort() {
        MemorySettingsRepository repository = new MemorySettingsRepository(AiSettings.EMPTY, new MemorySecretStore());
        FakeAgentPorts ports = new FakeAgentPorts();
        ports.setCompatibleVoiceModels(List.of(
                new AgentModelOption("chatgpt", "gpt-live-1.1", "ChatGPT", "gpt-live-1.1", true, true, true, true),
                new AgentModelOption("qwen", "qwen3.8-omni-flash-realtime", "Qwen", "qwen3.8-omni-flash-realtime", false, false, true, true)
        ));

        AiVoiceModelSelectViewModel viewModel = new AiVoiceModelSelectViewModel(
                new LoadAiSettings(repository),
                new ObserveAiSettings(repository),
                new SaveAiSettings(repository),
                ports);

        viewModel.start();

        AiVoiceModelSelectUiState state = viewModel.uiState().getValue();
        assertTrue(state != null && state.loaded());
        assertEquals(2, state.options().size());
        assertEquals("chatgpt", state.options().get(0).id());
        assertTrue(state.options().get(0).configured());
        assertTrue(state.options().get(0).selected());
        assertEquals("qwen", state.options().get(1).id());
        assertFalse(state.options().get(1).configured());
    }

    @Test
    public void togglingGlobalAiSwitchGatesSelectionAndSyncsControlPort() {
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
        assertTrue(viewModel.uiState().getValue().aiEnabled());

        viewModel.setAiEnabled(false);
        assertFalse(ports.isGlobalEnabled());
        assertFalse(viewModel.uiState().getValue().aiEnabled());

        viewModel.selectModel(AiVoiceModel.QWEN.id());
        assertTrue(openEvents.isEmpty());

        viewModel.setAiEnabled(true);
        viewModel.selectModel(AiVoiceModel.QWEN.id());
        assertEquals(AiVoiceModel.QWEN, repository.load().voice().model());
        assertEquals(List.of(Boolean.TRUE), openEvents);
    }
}
