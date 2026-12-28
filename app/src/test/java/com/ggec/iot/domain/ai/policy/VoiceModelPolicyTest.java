package com.ggec.iot.domain.ai.policy;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.domain.ai.model.AiModel;
import com.ggec.iot.domain.ai.model.AiModelCategory;

import org.junit.Test;

import java.util.List;

/** 语音候选的筛选规则：只留实时类别，顺序不变。 */
public class VoiceModelPolicyTest {

    @Test
    public void keepsOnlyRealtimeModelsInOriginalOrder() {
        List<AiModel> raw = List.of(
                model("gpt-4o", AiModelCategory.TEXT),
                model("gpt-4o-realtime-preview", AiModelCategory.REALTIME),
                model("text-embedding-3-small", AiModelCategory.EMBEDDING),
                model("qwen-audio-3.1-realtime-flash", AiModelCategory.REALTIME));

        List<AiModel> usable = new VoiceModelPolicy().realtimeOnly(raw);

        assertEquals(List.of("gpt-4o-realtime-preview", "qwen-audio-3.1-realtime-flash"),
                usable.stream().map(AiModel::id).toList());
        assertTrue(usable.stream().allMatch(model -> model.category() == AiModelCategory.REALTIME));
    }

    @Test
    public void excludesNonConversationalRealtimeModelsSuchAsTranscribeTtsAndTranslate() {
        List<AiModel> raw = List.of(
                model("gpt-live-1.1", AiModelCategory.REALTIME),
                model("gpt-live-transcribe", AiModelCategory.REALTIME),
                model("gpt-realtime-whisper", AiModelCategory.REALTIME),
                model("gpt-realtime-translate", AiModelCategory.REALTIME),
                model("gpt-realtime", AiModelCategory.REALTIME),
                model("qwen3-tts-flash-realtime", AiModelCategory.REALTIME),
                model("qwen3-tts-vc-realtime", AiModelCategory.REALTIME),
                model("qwen3-asr-flash-realtime", AiModelCategory.REALTIME),
                model("paraformer-realtime-v2", AiModelCategory.REALTIME),
                model("paraformer-realtime-8k-v2", AiModelCategory.REALTIME),
                model("gummy-realtime-v1", AiModelCategory.REALTIME),
                model("fun-asr-realtime", AiModelCategory.REALTIME),
                model("funasr-realtime", AiModelCategory.REALTIME),
                model("sensevoice-realtime", AiModelCategory.REALTIME),
                model("cosyvoice-realtime", AiModelCategory.REALTIME),
                model("sambert-realtime", AiModelCategory.REALTIME),
                model("qwen3.5-livetranslate-flash-realtime", AiModelCategory.REALTIME),
                model("qwen3.8-omni-flash-realtime", AiModelCategory.REALTIME));

        List<AiModel> usable = new VoiceModelPolicy().realtimeOnly(raw);

        assertEquals(List.of("gpt-live-1.1", "gpt-realtime", "qwen3.8-omni-flash-realtime"),
                usable.stream().map(AiModel::id).toList());
    }

    @Test
    public void rankRealtimeModelsPutsFullFeaturedLatestFlagshipFirst() {
        List<AiModel> raw = List.of(
                model("gpt-live-1.1", AiModelCategory.REALTIME),
                model("gpt-4o-realtime-preview", AiModelCategory.REALTIME),
                model("gpt-realtime-mini", AiModelCategory.REALTIME),
                model("gpt-realtime-2025-08-28", AiModelCategory.REALTIME),
                model("gpt-realtime", AiModelCategory.REALTIME),
                model("gpt-realtime-1.5", AiModelCategory.REALTIME));

        List<AiModel> ranked = VoiceModelPolicy.rankRealtimeModels(raw);

        assertEquals("gpt-realtime-1.5", ranked.get(0).id());
        assertEquals("gpt-realtime", ranked.get(1).id());
        assertEquals("gpt-realtime-2025-08-28", ranked.get(2).id());
        assertEquals("gpt-realtime-mini", ranked.get(3).id());
        assertEquals("gpt-4o-realtime-preview", ranked.get(4).id());
        assertEquals("gpt-live-1.1", ranked.get(5).id());
    }

    private static AiModel model(String id, AiModelCategory category) {
        return new AiModel(id, id, null, null, java.util.Set.of(), false, category);
    }
}
