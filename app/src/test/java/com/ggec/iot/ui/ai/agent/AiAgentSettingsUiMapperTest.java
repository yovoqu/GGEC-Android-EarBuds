package com.ggec.iot.ui.ai.agent;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.domain.ai.model.AiChatPreferences;
import com.ggec.iot.domain.ai.model.AiCompanionPreferences;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.model.AiVoiceConfig;

import org.junit.Test;

import java.util.List;
import java.util.Set;

public final class AiAgentSettingsUiMapperTest {

    private final AiAgentSettingsUiMapper mapper = new AiAgentSettingsUiMapper();

    @Test
    public void mapsDeviceAgnosticCompanionPreferences() {
        AiCompanionPreferences custom = AiCompanionPreferences.builder()
                .sensitivity(AiCompanionPreferences.Sensitivity.OFF)
                .quietHoursEnabled(false)
                .enabledHelpDomains(Set.of(
                        AiCompanionPreferences.HelpDomain.SAFETY_ERROR,
                        AiCompanionPreferences.HelpDomain.LIFE_EFFICIENCY))
                .enabledDeliveryChannels(Set.of(
                        AiCompanionPreferences.DeliveryChannel.ORB_MICRO_BUBBLE,
                        AiCompanionPreferences.DeliveryChannel.SYSTEM_NOTIFICATION))
                .build();
        AiSettings settings = new AiSettings(
                List.of(), null, AiVoiceConfig.DEFAULT, AiChatPreferences.DEFAULT, custom);

        AiAgentSettingsUiState.Companion ui = mapper.map(settings).companion();

        assertEquals(AiCompanionPreferences.Sensitivity.OFF, ui.sensitivity());
        assertFalse(ui.controlsEnabled());
        assertEquals(4, ui.sensitivityOptions().size());
        assertTrue(ui.sensitivityOptions().get(0).selected());
        assertFalse(ui.quietHoursEnabled());

        assertEquals(4, ui.helpDomains().size());
        assertTrue(ui.helpDomains().get(0).enabled());
        assertFalse(ui.helpDomains().get(1).enabled());
        assertTrue(ui.helpDomains().get(2).enabled());
        assertFalse(ui.helpDomains().get(3).enabled());

        assertEquals(4, ui.deliveryChannels().size());
        assertFalse(ui.deliveryChannels().get(0).enabled());
        assertFalse(ui.deliveryChannels().get(1).enabled());
        assertTrue(ui.deliveryChannels().get(2).enabled());
        assertTrue(ui.deliveryChannels().get(3).enabled());
    }
}
