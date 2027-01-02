package com.ggec.iot.provider.biz_agent.runtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.spi.AmbientPolicySpi;

import org.junit.Test;

public final class AgentRuntimeAssemblerPolicyTest {

    @Test
    public void ambientPolicyIncludesGgecWakePhrasesDirectPatternsAndEnglishArbiterPrompt() {
        AmbientPolicySpi policy = AgentRuntimeAssembler.createAmbientPolicy();

        assertTrue(policy.wakePhrases().contains("ggec"));
        assertTrue(policy.wakePhrases().contains("ggec bot"));
        assertTrue(policy.wakePhrases().contains("小g"));
        assertFalse(policy.directCommandPatterns().isEmpty());
        assertFalse(policy.urgentSafetyPhrases().isEmpty());

        String prompt = policy.arbiterPromptDirective(GgecBotPersonaPolicy.HOST_DISPLAY_NAME);
        assertTrue(prompt.contains("GGEC Bot"));
        assertTrue(prompt.contains("DEFAULT TO SILENCE"));
        assertTrue(prompt.contains("\"reply\":true|false"));
    }

    @Test
    public void hostPersonaOwnsGgecBrandCameraAlbumBoundaryAndHardwareErrorGuidance() {
        HostPersonaOverride persona = GgecBotPersonaPolicy.createHostPersona();

        assertEquals("GGEC Bot", persona.displayName());
        assertEquals(GgecBotPersonaPolicy.HOST_DISPLAY_NAME, AgentRuntimeAssembler.HOST_DISPLAY_NAME);
        assertTrue(persona.brandIdentity().contains("GGEC Bot"));
        assertTrue(persona.coreStyle().contains("get_camera_image"));
        assertTrue(persona.coreStyle().contains("save_image_to_album"));
        assertTrue(persona.coreStyle().contains("CAMERA_COVERED"));
        assertTrue(persona.coreStyle().contains("BUSY_MEETING_RECORD"));
        assertTrue(persona.coreStyle().contains("BUSY_AUDIO_SESSION"));
        assertTrue(persona.coreStyle().contains("DISCONNECTED"));
    }
}
