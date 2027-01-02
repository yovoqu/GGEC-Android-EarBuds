package com.ggec.iot.data.ai.json;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.ggec.iot.data.store.DocumentFormatException;
import com.ggec.iot.domain.ai.model.AiCompanionPreferences;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.model.AiSettingsChanges;

import org.json.JSONObject;
import org.junit.Test;

import java.util.Set;

public final class AiSettingsJsonCompanionPreferencesTest {

    private final AiSettingsJson codec = new AiSettingsJson();

    @Test
    public void roundTripsCompanionPreferencesAndDefaultsWhenAbsentOrWithLegacyDeviceField() throws Exception {
        AiCompanionPreferences custom = AiCompanionPreferences.builder()
                .sensitivity(AiCompanionPreferences.Sensitivity.PROACTIVE)
                .quietHoursEnabled(false)
                .quietStartHour(22)
                .quietEndHour(8)
                .enabledHelpDomains(Set.of(
                        AiCompanionPreferences.HelpDomain.SAFETY_ERROR,
                        AiCompanionPreferences.HelpDomain.ENVIRONMENT_OBJECT))
                .enabledDeliveryChannels(Set.of(
                        AiCompanionPreferences.DeliveryChannel.CHAT_TIMELINE_CARD,
                        AiCompanionPreferences.DeliveryChannel.ORB_MICRO_BUBBLE))
                .build();

        AiSettings settings = AiSettingsChanges.companionPreferences(custom).apply(AiSettings.EMPTY);
        String encoded = codec.encode(settings);
        JSONObject encodedRoot = new JSONObject(encoded);
        assertFalse("Device-coupled preferredImageIntervalSec must not be encoded in Agent preferences",
                encodedRoot.getJSONObject("companionPreferences").has("preferredImageIntervalSec"));
        AiSettings decoded = codec.decode(encoded);

        assertEquals(custom, decoded.companionPreferences());
        assertFalse(decoded.companionPreferences().quietHoursEnabled());

        // Legacy v7 document containing deprecated preferredImageIntervalSec still decodes cleanly
        encodedRoot.getJSONObject("companionPreferences").put("preferredImageIntervalSec", 1);
        AiSettings legacyWithField = codec.decode(encodedRoot.toString());
        assertEquals(custom, legacyWithField.companionPreferences());

        // Legacy v7 document without companionPreferences defaults cleanly to AiCompanionPreferences.DEFAULT
        JSONObject root = new JSONObject(encoded);
        root.remove("companionPreferences");
        AiSettings legacyDecoded = codec.decode(root.toString());
        assertEquals(AiCompanionPreferences.DEFAULT, legacyDecoded.companionPreferences());
    }

    @Test
    public void rejectsUnknownCompanionEnumValues() throws Exception {
        String encoded = codec.encode(AiSettings.EMPTY);

        JSONObject badSensitivity = new JSONObject(encoded);
        badSensitivity.getJSONObject("companionPreferences").put("sensitivity", "HYPERACTIVE");
        assertEquals("companionPreferences.sensitivity",
                expectFormat(() -> codec.decode(badSensitivity.toString())).field());

        JSONObject badDomain = new JSONObject(encoded);
        badDomain.getJSONObject("companionPreferences").getJSONArray("enabledHelpDomains").put("UNKNOWN_DOMAIN");
        assertEquals("companionPreferences.enabledHelpDomains",
                expectFormat(() -> codec.decode(badDomain.toString())).field());

        JSONObject badChannel = new JSONObject(encoded);
        badChannel.getJSONObject("companionPreferences").getJSONArray("enabledDeliveryChannels").put("FAX");
        assertEquals("companionPreferences.enabledDeliveryChannels",
                expectFormat(() -> codec.decode(badChannel.toString())).field());
    }

    @Test
    public void withersAndNormalizationPreserveValidBounds() {
        AiCompanionPreferences normalized = new AiCompanionPreferences(
                AiCompanionPreferences.Sensitivity.RESERVED,
                true,
                -3,
                99,
                Set.of(AiCompanionPreferences.HelpDomain.SAFETY_ERROR),
                Set.of(AiCompanionPreferences.DeliveryChannel.VOICE_WHISPER));
        assertEquals(0, normalized.quietStartHour());
        assertEquals(23, normalized.quietEndHour());

        AiCompanionPreferences toggled = normalized
                .withHelpDomainEnabled(AiCompanionPreferences.HelpDomain.LIFE_EFFICIENCY, true)
                .withDeliveryChannelEnabled(AiCompanionPreferences.DeliveryChannel.VOICE_WHISPER, false)
                .withDeliveryChannelEnabled(AiCompanionPreferences.DeliveryChannel.SYSTEM_NOTIFICATION, true);
        assertTrue(toggled.enabledHelpDomains().contains(AiCompanionPreferences.HelpDomain.LIFE_EFFICIENCY));
        assertFalse(toggled.enabledDeliveryChannels().contains(AiCompanionPreferences.DeliveryChannel.VOICE_WHISPER));
        assertTrue(toggled.enabledDeliveryChannels().contains(AiCompanionPreferences.DeliveryChannel.SYSTEM_NOTIFICATION));
    }

    private static DocumentFormatException expectFormat(Runnable action) {
        try {
            action.run();
            fail("expected DocumentFormatException");
            throw new IllegalStateException("unreachable");
        } catch (DocumentFormatException expected) {
            return expected;
        }
    }
}
