package com.ggec.iot.data.ai.json;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import com.ggec.iot.data.store.DocumentFormatException;
import com.ggec.iot.domain.ai.model.AiChatPreferences;
import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.model.AiInteractionMode;
import com.ggec.iot.domain.ai.model.AiModel;
import com.ggec.iot.domain.ai.model.AiModelCategory;
import com.ggec.iot.domain.ai.model.AiModelFeature;
import com.ggec.iot.domain.ai.model.AiPlatformConfig;
import com.ggec.iot.domain.ai.model.AiProtocol;
import com.ggec.iot.domain.ai.model.AiSelection;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.domain.ai.model.AiSpeedResult;
import com.ggec.iot.domain.ai.model.AiVoiceConfig;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.voice.VoiceTurnPolicy;

import org.junit.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

public final class AiJsonTest {

    private final AiSettingsJson settingsJson = new AiSettingsJson();

    @Test
    public void settingsRoundTripWithoutTheKey() {
        AiModel reasoning = new AiModel("deepseek-reasoner", "DeepSeek R", 64_000, 8_000,
                Set.of(AiModelFeature.REASONING, AiModelFeature.VISION), false, null);
        AiSpeedResult ok = new AiSpeedResult("deepseek-chat", AiSpeedResult.Status.OK, 320, 710, null, null, 77, 42);
        AiSpeedResult failed = new AiSpeedResult("deepseek-reasoner", AiSpeedResult.Status.FAILED, -1, 40,
                AiFailureKind.AUTHENTICATION, "bad key", 78, -1);
        AiPlatformConfig platform = new AiPlatformConfig("custom-1a2b3c4d", "openai-compatible", "公司网关",
                "https://gw.example.com", true, AiProtocol.RESPONSES,
                List.of(new AiModel("deepseek-chat", "deepseek-chat", null, null, Set.of(), false, null),
                        reasoning, AiModel.manual("mine")),
                1234L, Map.of("deepseek-chat", ok, "deepseek-reasoner", failed));
        AiSettings settings = new AiSettings(List.of(platform),
                new AiSelection("custom-1a2b3c4d", "mine"),
                new AiVoiceConfig(AiVoiceModel.QWEN, Set.of(AiVoiceModel.QWEN), Map.of()),
                new AiChatPreferences("sys \"quoted\"\nline", false, false, AiInteractionMode.VOICE));

        String text = settingsJson.encode(settings);
        AiSettings decoded = settingsJson.decode(text);

        assertFalse("keys never reach the settings document", text.contains("sk-secret-value"));
        assertFalse("voice keys never reach the settings document", text.contains("sk-voice-secret"));
        AiPlatformConfig round = decoded.platforms().get(0);
        assertFalse("文档不保存密钥，解出来是未配置", round.configured());
        assertEquals(platform.withoutCredential(), round);
        assertEquals(42, round.speedResults().get("deepseek-chat").outputTokens());
        assertEquals(settings.textSelection(), decoded.textSelection());
        assertEquals(settings.voice().model(), decoded.voice().model());
        assertFalse(decoded.voice().configured());
        assertEquals(settings.preferences(), decoded.preferences());
        assertEquals(AiInteractionMode.VOICE, decoded.preferences().lastSettingsMode());
        assertEquals(failed, round.speedResults().get("deepseek-reasoner"));
        assertTrue(round.model("mine").orElseThrow().manual());
        assertTrue(round.model("deepseek-reasoner").orElseThrow().features().contains(AiModelFeature.VISION));
    }

    @Test
    public void voiceProviderStateRoundTripsPerProvider() {
        AiVoiceConfig voice = new AiVoiceConfig(AiVoiceModel.CHATGPT,
                Set.of(AiVoiceModel.CHATGPT), Map.of())
                .withBaseUrl("https://gw.example.com/")
                .withRealtimeModels(List.of(
                        new AiModel("gpt-realtime", "gpt-realtime", null, null, Set.of(), false, AiModelCategory.REALTIME),
                        new AiModel("gpt-4o-realtime-preview", "gpt-4o-realtime-preview",
                                null, null, Set.of(), false, AiModelCategory.REALTIME)))
                .withRealtimeModel("gpt-4o-realtime-preview")
                .withTurnPolicy(VoiceTurnPolicy.BARGE_IN);
        AiSettings settings = new AiSettings(List.of(), null, voice, AiChatPreferences.DEFAULT);

        String text = settingsJson.encode(settings);
        AiVoiceConfig decoded = settingsJson.decode(text).voice();

        assertFalse(text.contains("sk-gpt"));
        assertEquals("https://gw.example.com", decoded.baseUrl());
        assertEquals(2, decoded.realtimeModels().size());
        assertEquals("gpt-4o-realtime-preview", decoded.realtimeModelId());
        assertFalse(decoded.configured());
        assertEquals(VoiceTurnPolicy.BARGE_IN, decoded.turnPolicy());
        assertTrue(text.contains("\"turnPolicy\":\"barge_in\""));
    }

    @Test
    public void legacyDefaultDuplexMigratesCleanlyToVoiceTurnPolicy() {
        AiVoiceConfig migratedBargeIn = settingsJson.decode("""
                {"v":7,"platforms":[],
                 "voice":{"model":"chatgpt","defaultDuplex":"full_duplex","providers":{}},
                 "preferences":{"systemPrompt":"x","showReasoning":true,"showUserBubbleWithReply":true,"lastSettingsMode":"TEXT"}}
                """).voice();
        assertEquals(VoiceTurnPolicy.BARGE_IN, migratedBargeIn.turnPolicy());

        AiVoiceConfig migratedTurnByTurn = settingsJson.decode("""
                {"v":7,"platforms":[],
                 "voice":{"model":"chatgpt","defaultDuplex":"half_duplex","providers":{}},
                 "preferences":{"systemPrompt":"x","showReasoning":true,"showUserBubbleWithReply":true,"lastSettingsMode":"TEXT"}}
                """).voice();
        assertEquals(VoiceTurnPolicy.TURN_BY_TURN, migratedTurnByTurn.turnPolicy());

        assertEquals("voice.defaultDuplex", expectFormat(() -> settingsJson.decode("""
                {"v":7,"platforms":[],
                 "voice":{"model":"chatgpt","defaultDuplex":"alien_duplex","providers":{}},
                 "preferences":{"systemPrompt":"x","showReasoning":true,"showUserBubbleWithReply":true,"lastSettingsMode":"TEXT"}}
                """)).field());

        assertEquals("voice.turnPolicy", expectFormat(() -> settingsJson.decode("""
                {"v":7,"platforms":[],
                 "voice":{"model":"chatgpt","providers":{}},
                 "preferences":{"systemPrompt":"x","showReasoning":true,"showUserBubbleWithReply":true,"lastSettingsMode":"TEXT"}}
                """)).field());
    }

    @Test
    public void unsupportedVersionIsRejectedBeforeAnyFieldIsRead() {
        DocumentFormatException failure = expectFormat(() -> settingsJson.decode(
                "{\"v\":5,\"preferences\":{},\"voice\":{},\"platforms\":[]}"));
        assertEquals("v", failure.field());
    }

    @Test
    public void aDocumentWithoutVersionIsCorrupt() {
        assertEquals("v", expectFormat(() -> settingsJson.decode(
                "{\"preferences\":{},\"voice\":{},\"platforms\":[]}")).field());
    }

    @Test
    public void missingRequiredFieldsAreCorrupt() {
        assertEquals("lastSettingsMode", expectFormat(() -> settingsJson.decode("""
                {"v":7,
                 "voice":{"model":"chatgpt","turnPolicy":"turn_by_turn","providers":{}},
                 "platforms":[],
                 "preferences":{"systemPrompt":"x","showReasoning":true,"showUserBubbleWithReply":true}}
                """)).field());
        assertEquals("showUserBubbleWithReply", expectFormat(() -> settingsJson.decode("""
                {"v":7,
                 "voice":{"model":"chatgpt","turnPolicy":"turn_by_turn","providers":{}},
                 "platforms":[],
                 "preferences":{"systemPrompt":"x","showReasoning":true,"lastSettingsMode":"TEXT"}}
                """)).field());
        assertEquals("templateId", expectFormat(() -> settingsJson.decode("""
                {"v":7,
                 "voice":{"model":"chatgpt","turnPolicy":"turn_by_turn","providers":{}},
                 "platforms":[{"id":"p","name":"p","protocol":"chat_completions","models":[],"speed":[],"fetchedAt":0}],
                 "preferences":{"systemPrompt":"x","showReasoning":true,"showUserBubbleWithReply":true,"lastSettingsMode":"TEXT"}}
                """)).field());
    }

    @Test
    public void unknownEnumValuesAreCorruptNotDefaults() {
        assertEquals("platforms.p.protocol", expectFormat(() -> settingsJson.decode("""
                {"v":7,
                 "voice":{"model":"chatgpt","turnPolicy":"turn_by_turn","providers":{}},
                 "platforms":[{"id":"p","templateId":"t","name":"p","protocol":"warp_drive",
                   "models":[],"speed":[],"fetchedAt":0}],
                 "preferences":{"systemPrompt":"x","showReasoning":true,"showUserBubbleWithReply":true,"lastSettingsMode":"TEXT"}}
                """)).field());

        assertEquals("voice.model", expectFormat(() -> settingsJson.decode("""
                {"v":7,"platforms":[],
                 "voice":{"model":"some-other-vendor","turnPolicy":"turn_by_turn","providers":{}},
                 "preferences":{"systemPrompt":"x","showReasoning":true,"showUserBubbleWithReply":true,"lastSettingsMode":"TEXT"}}
                """)).field());

        assertEquals("voice.turnPolicy", expectFormat(() -> settingsJson.decode("""
                {"v":7,"platforms":[],
                 "voice":{"model":"chatgpt","turnPolicy":"warp_turn","providers":{}},
                 "preferences":{"systemPrompt":"x","showReasoning":true,"showUserBubbleWithReply":true,"lastSettingsMode":"TEXT"}}
                """)).field());

        assertEquals("preferences.lastSettingsMode", expectFormat(() -> settingsJson.decode("""
                {"v":7,"platforms":[],
                 "voice":{"model":"chatgpt","turnPolicy":"turn_by_turn","providers":{}},
                 "preferences":{"systemPrompt":"x","showReasoning":true,"showUserBubbleWithReply":true,"lastSettingsMode":"VIDEO"}}
                """)).field());
    }

    @Test
    public void legacyKeysAreNotAcceptedAnyMore() {
        DocumentFormatException failure = expectFormat(() -> settingsJson.decode("""
                {"v":7,"platforms":[],
                 "voice":{"model":"chatgpt","turnPolicy":"turn_by_turn",
                   "providers":{"chatgpt":{"baseUrl":"","realtimeModel":"",
                     "realtimeModels":[{"id":"gpt-realtime","category":"realtime"}]}}},
                 "preferences":{"systemPrompt":"x","showReasoning":true,"showUserBubbleWithReply":true,"lastSettingsMode":"TEXT"}}
                """));
        assertEquals("models", failure.field());
    }

    @Test
    public void documentsThatAreNotObjectsAreRejected() {
        for (String text : new String[] {"", "not json", "[1,2]"}) {
            expectFormat(() -> settingsJson.decode(text));
        }
    }

    private static DocumentFormatException expectFormat(Runnable action) {
        try {
            action.run();
            fail("expected the document to be rejected");
            throw new IllegalStateException("unreachable");
        } catch (DocumentFormatException expected) {
            return expected;
        }
    }
}
