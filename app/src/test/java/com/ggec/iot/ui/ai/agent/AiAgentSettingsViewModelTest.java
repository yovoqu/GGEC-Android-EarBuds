package com.ggec.iot.ui.ai.agent;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import androidx.arch.core.executor.testing.InstantTaskExecutorRule;

import com.ggec.iot.domain.ai.model.AiCompanionPreferences;
import com.ggec.iot.domain.ai.usecase.LoadAiSettings;
import com.ggec.iot.domain.ai.usecase.ObserveAiSettings;
import com.ggec.iot.domain.ai.usecase.ObserveAiSettingsPersistence;
import com.ggec.iot.domain.ai.usecase.SaveAiSettings;
import com.ggec.iot.testing.ai.AiFixtures;
import com.ggec.iot.testing.ai.MemorySecretStore;
import com.ggec.iot.testing.ai.MemorySettingsRepository;

import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;

public final class AiAgentSettingsViewModelTest {

    @Rule
    public final InstantTaskExecutorRule tasks = new InstantTaskExecutorRule();

    private final MemorySecretStore secrets = new MemorySecretStore();
    private final MemorySettingsRepository settings =
            new MemorySettingsRepository(AiFixtures.readySettings(), secrets);
    private AiAgentSettingsViewModel viewModel;

    @Before
    public void setUp() {
        viewModel = new AiAgentSettingsViewModel(
                new LoadAiSettings(settings),
                new ObserveAiSettings(settings),
                new ObserveAiSettingsPersistence(settings),
                new SaveAiSettings(settings),
                new AiAgentSettingsUiMapper());
        viewModel.start();
    }

    @Test
    public void updatesCompanionPreferencesThroughSingleSettingsRepository() {
        viewModel.selectSensitivity(AiCompanionPreferences.Sensitivity.PROACTIVE);
        viewModel.setQuietHoursEnabled(false);
        viewModel.setHelpDomainEnabled(AiCompanionPreferences.HelpDomain.EMOTIONAL_COMPANION, false);
        viewModel.setDeliveryChannelEnabled(AiCompanionPreferences.DeliveryChannel.VOICE_WHISPER, false);

        AiCompanionPreferences stored = settings.load().companionPreferences();
        assertEquals(AiCompanionPreferences.Sensitivity.PROACTIVE, stored.sensitivity());
        assertFalse(stored.quietHoursEnabled());
        assertFalse(stored.enabledHelpDomains().contains(AiCompanionPreferences.HelpDomain.EMOTIONAL_COMPANION));
        assertFalse(stored.enabledDeliveryChannels().contains(AiCompanionPreferences.DeliveryChannel.VOICE_WHISPER));

        AiAgentSettingsUiState.Companion ui = viewModel.uiState().getValue().companion();
        assertEquals(AiCompanionPreferences.Sensitivity.PROACTIVE, ui.sensitivity());
        assertTrue(ui.controlsEnabled());
        assertFalse(ui.quietHoursEnabled());
    }
}
