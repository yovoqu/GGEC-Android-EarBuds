package com.ggec.iot.provider.lib_ai.realtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.domain.ai.model.AiToolSpec;
import com.ggec.iot.domain.ai.port.AiRealtimeLink;
import com.yovo.lib_ai.realtime.YoRealtimeConfig;

import java.util.List;
import com.yovo.lib_ai.realtime.YoRealtimeDialect;
import com.yovo.lib_ai.realtime.YoRealtimeNoiseReduction;
import com.yovo.lib_ai.realtime.YoRealtimeTurnDetection;

import org.junit.Test;

public final class RealtimeLinkAdapterTest {

    @Test
    public void openAiGaModelsConfigureTranscriptionVoiceNoiseAndBargeIn() {
        YoRealtimeConfig config = RealtimeLinkAdapter.toSdkConfig(new AiRealtimeLink.Config(
                "https://api.openai.com", "sk-test", "gpt-realtime", true));

        assertEquals(YoRealtimeDialect.OPENAI_GA, config.dialect());
        assertEquals("marin", config.voice());
        assertNotNull(config.instructions());
        assertNotNull(config.transcription());
        assertEquals("gpt-4o-mini-transcribe", config.transcription().model());
        assertEquals(YoRealtimeNoiseReduction.NEAR_FIELD, config.noiseReduction());
        YoRealtimeTurnDetection.OpenAi turn =
                (YoRealtimeTurnDetection.OpenAi) config.turnDetection();
        assertNotNull(turn);
        assertTrue(Boolean.TRUE.equals(turn.interruptResponse()));
    }

    @Test
    public void previewModelsFallBackToOpenAiBetaWithWhisper() {
        YoRealtimeConfig config = RealtimeLinkAdapter.toSdkConfig(new AiRealtimeLink.Config(
                "https://api.openai.com", "sk-test", "gpt-4o-realtime-preview", false));

        assertEquals(YoRealtimeDialect.OPENAI_BETA, config.dialect());
        assertNotNull(config.transcription());
        assertEquals("whisper-1", config.transcription().model());
    }

    @Test
    public void liveModelsConfigureLiveDialectAndForwardMuteAndStreamingTranscripts() {
        YoRealtimeConfig config = RealtimeLinkAdapter.toSdkConfig(new AiRealtimeLink.Config(
                "https://api.openai.com", "sk-live", "gpt-live-1.1", true));

        assertEquals(YoRealtimeDialect.OPENAI_LIVE, config.dialect());
        assertEquals("marin", config.voice());
        assertNotNull(config.instructions());
        assertNull(config.transcription());
        assertNull(config.noiseReduction());
        assertTrue(config.turnDetection() instanceof YoRealtimeTurnDetection.Native);
    }

    @Test
    public void qwenModelsKeepQwenDialectAndDefaults() {
        YoRealtimeConfig config = RealtimeLinkAdapter.toSdkConfig(new AiRealtimeLink.Config(
                "https://dashscope.aliyuncs.com", "sk-qwen", "qwen3.8-omni-flash-realtime", true));

        assertEquals(YoRealtimeDialect.QWEN, config.dialect());
        assertEquals("Tina", config.voice());
        assertNotNull(config.instructions());
        assertNull(config.transcription());
        assertNull(config.noiseReduction());
    }

    @Test
    public void customInstructionsOverrideDefaultVoiceInstructionsAndBlankFallsBack() {
        YoRealtimeConfig custom = RealtimeLinkAdapter.toSdkConfig(new AiRealtimeLink.Config(
                "https://api.openai.com", "sk-live", "gpt-live-1.1", true, "请只用粤语简洁回答。"));
        assertEquals("请只用粤语简洁回答。", custom.instructions());

        YoRealtimeConfig blank = RealtimeLinkAdapter.toSdkConfig(new AiRealtimeLink.Config(
                "https://api.openai.com", "sk-live", "gpt-live-1.1", true, "   "));
        assertTrue(blank.instructions().contains("helpful voice assistant"));
    }

    @Test
    public void liveModelRoutesToToolCapableGaModelWhenToolsAreAttached() {
        AiToolSpec photoTool = new AiToolSpec("capture_photo", "拍照", "{\"type\":\"object\"}");
        YoRealtimeConfig withTools = RealtimeLinkAdapter.toSdkConfig(new AiRealtimeLink.Config(
                "https://api.openai.com", "sk-live", "gpt-live-1.1", true, null, List.of(photoTool)));
        assertEquals(YoRealtimeDialect.OPENAI_GA, withTools.dialect());
        assertEquals("gpt-realtime", withTools.model());
        assertEquals(1, withTools.tools().size());
    }
}
