package com.yovo.lib_ai.realtime;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.yovo.lib_ai.models.YoModelInfo;
import com.yovo.lib_ai.models.YoModelInference;

import org.junit.Test;

import java.util.List;

public final class YoChatGptRealtimeTest {

    @Test
    public void chatGptSpeaksGaLiveAndBetaAndDefaultsToFullFeaturedGa() {
        assertEquals(
                List.of(YoRealtimeDialect.OPENAI_GA, YoRealtimeDialect.OPENAI_LIVE, YoRealtimeDialect.OPENAI_BETA),
                YoChatGptRealtime.dialects());
        assertEquals(YoRealtimeDialect.OPENAI_GA, YoChatGptRealtime.defaultDialect());
        assertEquals("gpt-realtime", YoChatGptRealtime.defaultModel());
        assertFalse(YoChatGptRealtime.dialects().contains(YoRealtimeDialect.QWEN));
        assertEquals("https://api.openai.com", YoChatGptRealtime.officialBaseUrl());

        YoRealtimeCapabilities gaCaps = YoRealtimeCapabilities.resolve(
                YoChatGptRealtime.officialBaseUrl(), "gpt-realtime");
        assertTrue(gaCaps.isFullFeatured());
        assertTrue(gaCaps.toolCalling());
        assertTrue(gaCaps.visionInput());
        assertFalse(gaCaps.nativeFullDuplex());

        YoRealtimeCapabilities liveCaps = YoRealtimeCapabilities.resolve(
                YoChatGptRealtime.officialBaseUrl(), "gpt-live-1.1");
        assertFalse(liveCaps.isFullFeatured());
        assertFalse(liveCaps.toolCalling());
        assertFalse(liveCaps.visionInput());
        assertTrue(liveCaps.nativeFullDuplex());

        YoRealtimeCapabilities qwenCaps = YoRealtimeCapabilities.resolve(
                "https://dashscope.aliyuncs.com", "qwen3.8-omni-flash-realtime");
        assertTrue(qwenCaps.isFullFeatured());
        assertTrue(qwenCaps.semanticVad());
        assertEquals(YoRealtimeCapabilities.QWEN_MAX_IMAGE_BYTES, qwenCaps.maxImagePayloadBytes());
        int worstCaseBase64FrameBytes = ((qwenCaps.maxImagePayloadBytes() + 2) / 3) * 4 + 2048;
        assertTrue("Qwen Base64 + JSON envelope must stay strictly under DashScope 262144-byte WS limit",
                worstCaseBase64FrameBytes <= 262_144);
    }

    @Test
    public void onlyConversationalVoiceModelsAreOffered() {
        List<YoModelInfo> offered = YoChatGptRealtime.offered(List.of(
                info("gpt-4o"),
                info("gpt-realtime-2.1"),
                info("gpt-live-1.1"),
                info("gpt-live-transcribe"),
                info("gpt-realtime-whisper"),
                info("gpt-realtime")));

        assertEquals(3, offered.size());
        assertEquals("gpt-realtime-2.1", offered.get(0).id());
        assertEquals("gpt-live-1.1", offered.get(1).id());
        assertEquals("gpt-realtime", offered.get(2).id());
        assertTrue(YoChatGptRealtime.offered(List.of(info("whisper-1"))).isEmpty());
    }

    private static YoModelInfo info(String id) {
        return YoModelInfo.builder(YoModelInference.infer(id)).build();
    }
}
