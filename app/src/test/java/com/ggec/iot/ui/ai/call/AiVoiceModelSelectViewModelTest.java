package com.ggec.iot.ui.ai.call;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.arch.core.executor.testing.InstantTaskExecutorRule;

import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.usecase.LoadAiSettings;
import com.ggec.iot.domain.ai.usecase.ObserveAiSettings;
import com.ggec.iot.domain.ai.usecase.SaveAiSettings;
import com.ggec.iot.testing.ai.MemorySecretStore;
import com.ggec.iot.testing.ai.MemorySettingsRepository;

import org.junit.Rule;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public class AiVoiceModelSelectViewModelTest {

    @Rule
    public final InstantTaskExecutorRule tasks = new InstantTaskExecutorRule();

    @Test
    public void loadsChatGptAndQwenWithDefaultLiveModel() {
        MemorySecretStore secrets = new MemorySecretStore();
        MemorySettingsRepository repository = new MemorySettingsRepository(AiSettings.EMPTY, secrets);
        repository.saveVoiceKey(AiVoiceModel.CHATGPT, "sk-builtin");
        AiVoiceModelSelectViewModel viewModel = new AiVoiceModelSelectViewModel(
                new LoadAiSettings(repository),
                new ObserveAiSettings(repository),
                new SaveAiSettings(repository));

        viewModel.start();

        AiVoiceModelSelectUiState state = viewModel.uiState().getValue();
        assertTrue(state != null && state.loaded());
        assertEquals(2, state.options().size());

        AiVoiceModelSelectUiState.Option chatgpt = state.options().get(0);
        assertEquals(AiVoiceModel.CHATGPT.id(), chatgpt.id());
        assertEquals("ChatGPT", chatgpt.name());
        assertEquals("gpt-live-1.1", chatgpt.realtimeModel());
        assertTrue(chatgpt.configured());
        assertTrue(chatgpt.selected());

        AiVoiceModelSelectUiState.Option qwen = state.options().get(1);
        assertEquals(AiVoiceModel.QWEN.id(), qwen.id());
        assertEquals("Qwen", qwen.name());
        assertEquals("qwen3.8-omni-flash-realtime", qwen.realtimeModel());
        assertFalse(qwen.configured());
        assertFalse(qwen.selected());
    }

    @Test
    public void selectingModelPersistsChoiceAndEmitsOpenCallEvent() {
        MemorySecretStore secrets = new MemorySecretStore();
        MemorySettingsRepository repository = new MemorySettingsRepository(AiSettings.EMPTY, secrets);
        AiVoiceModelSelectViewModel viewModel = new AiVoiceModelSelectViewModel(
                new LoadAiSettings(repository),
                new ObserveAiSettings(repository),
                new SaveAiSettings(repository));
        List<Boolean> openEvents = new ArrayList<>();
        viewModel.openCall().observeForever(openEvents::add);
        viewModel.start();

        viewModel.selectModel(AiVoiceModel.QWEN.id());

        assertEquals(AiVoiceModel.QWEN, repository.load().voice().model());
        assertEquals(List.of(Boolean.TRUE), openEvents);
    }
}
