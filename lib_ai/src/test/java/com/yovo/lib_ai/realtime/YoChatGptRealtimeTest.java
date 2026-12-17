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
    public void chatGptSpeaksLiveGaAndBetaAndDefaultsToLive() {
        assertEquals(
                List.of(YoRealtimeDialect.OPENAI_LIVE, YoRealtimeDialect.OPENAI_GA, YoRealtimeDialect.OPENAI_BETA),
                YoChatGptRealtime.dialects());
        assertEquals(YoRealtimeDialect.OPENAI_LIVE, YoChatGptRealtime.defaultDialect());
        assertEquals("gpt-live-1.1", YoChatGptRealtime.defaultModel());
        assertFalse(YoChatGptRealtime.dialects().contains(YoRealtimeDialect.QWEN));
        assertEquals("https://api.openai.com", YoChatGptRealtime.officialBaseUrl());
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
