package com.ggec.iot.ui.ai.settings;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.model.AiModel;
import com.ggec.iot.domain.ai.model.AiModelCategory;
import com.ggec.iot.domain.ai.model.AiModelFeature;

import org.junit.Test;

import java.util.List;
import java.util.Set;

/** 语音模型归组、功能全面最新优先排序与简洁能力标签验证。 */
public final class VoiceModelGrouperTest {

    @Test
    public void groupsQwenVersionsAndDatedSnapshotsWithLatestFirst() {
        List<AiModel> raw = List.of(
                model("qwen-omni-turbo-realtime-2025-05-08"),
                model("qwen-omni-turbo-realtime"),
                model("qwen-omni-turbo-realtime-latest"),
                model("qwen3-omni-flash-realtime-2025-09-15"),
                model("qwen3-omni-flash-realtime-2025-12-01"),
                model("qwen3-omni-flash-realtime"),
                model("qwen3.8-omni-flash-realtime"));

        List<AiSettingsUiState.VoiceModelGroup> groups = VoiceModelGrouper.group(raw);

        assertEquals(2, groups.size());
        AiSettingsUiState.VoiceModelGroup flash = groups.get(0);
        assertEquals("qwen3.8-omni-flash-realtime", flash.latest().id());
        assertEquals(List.of(R.string.ai_model_feature_vision, R.string.ai_model_feature_tools),
                flash.latest().featureTagRes());
        assertEquals(
                List.of("qwen3-omni-flash-realtime",
                        "qwen3-omni-flash-realtime-2025-12-01",
                        "qwen3-omni-flash-realtime-2025-09-15"),
                flash.older().stream().map(AiSettingsUiState.VoiceModelOption::id).toList());

        AiSettingsUiState.VoiceModelGroup turbo = groups.get(1);
        assertEquals("qwen-omni-turbo-realtime-latest", turbo.latest().id());
        assertEquals(
                List.of("qwen-omni-turbo-realtime", "qwen-omni-turbo-realtime-2025-05-08"),
                turbo.older().stream().map(AiSettingsUiState.VoiceModelOption::id).toList());
    }

    @Test
    public void groupsOpenAiRealtimeAheadOfLimitedLiveAndPreview() {
        List<AiModel> raw = List.of(
                model("gpt-4o-realtime-preview-2024-12-17"),
                model("gpt-4o-realtime-preview-2025-06-03"),
                model("gpt-4o-realtime-preview"),
                model("gpt-live-1.0"),
                model("gpt-live-1.1"),
                model("gpt-realtime-mini-2025-10-06"),
                model("gpt-realtime-mini"),
                model("gpt-realtime"));

        List<AiSettingsUiState.VoiceModelGroup> groups = VoiceModelGrouper.group(raw);

        assertEquals(4, groups.size());
        assertEquals("gpt-realtime", groups.get(0).latest().id());
        assertEquals(List.of(R.string.ai_model_feature_vision, R.string.ai_model_feature_tools),
                groups.get(0).latest().featureTagRes());

        assertEquals("gpt-realtime-mini", groups.get(1).latest().id());
        assertEquals(List.of("gpt-realtime-mini-2025-10-06"),
                groups.get(1).older().stream().map(AiSettingsUiState.VoiceModelOption::id).toList());

        assertEquals("gpt-4o-realtime-preview", groups.get(2).latest().id());
        assertEquals(
                List.of("gpt-4o-realtime-preview-2025-06-03", "gpt-4o-realtime-preview-2024-12-17"),
                groups.get(2).older().stream().map(AiSettingsUiState.VoiceModelOption::id).toList());

        assertEquals("gpt-live-1.1", groups.get(3).latest().id());
        assertEquals(List.of(R.string.ai_model_feature_full_duplex),
                groups.get(3).latest().featureTagRes());
        assertEquals(List.of("gpt-live-1.0"),
                groups.get(3).older().stream().map(AiSettingsUiState.VoiceModelOption::id).toList());
    }

    @Test
    public void groupsInfixVersionRealtimeModelsSuchAsGptRealtime21MiniAndQwenAudio() {
        List<AiModel> raw = List.of(
                model("gpt-realtime-mini-2025-12-15"),
                model("gpt-realtime-mini"),
                model("gpt-realtime-2.1-mini"),
                model("qwen-audio-3.0-realtime-flash"),
                model("qwen-audio-3.1-realtime-flash"));

        List<AiSettingsUiState.VoiceModelGroup> groups = VoiceModelGrouper.group(raw);

        assertEquals(2, groups.size());
        // gpt-realtime 系列支持视觉+工具，排在纯音频 qwen-audio 之前
        assertEquals("gpt-realtime-2.1-mini", groups.get(0).latest().id());
        assertEquals(List.of("gpt-realtime-mini", "gpt-realtime-mini-2025-12-15"),
                groups.get(0).older().stream().map(AiSettingsUiState.VoiceModelOption::id).toList());
        assertEquals("qwen-audio-3.1-realtime-flash", groups.get(1).latest().id());
        assertEquals(List.of("qwen-audio-3.0-realtime-flash"),
                groups.get(1).older().stream().map(AiSettingsUiState.VoiceModelOption::id).toList());
    }

    @Test
    public void singleModelFamilyHasEmptyOlderListAndExplicitFeaturesPreserved() {
        AiModel explicit = new AiModel("gpt-realtime-1.5", "gpt-realtime-1.5", null, null,
                Set.of(AiModelFeature.VISION, AiModelFeature.TOOLS), false, AiModelCategory.REALTIME);
        List<AiSettingsUiState.VoiceModelGroup> groups = VoiceModelGrouper.group(List.of(explicit));

        assertEquals(1, groups.size());
        assertEquals("gpt-realtime-1.5", groups.get(0).latest().id());
        assertEquals(List.of(R.string.ai_model_feature_vision, R.string.ai_model_feature_tools),
                groups.get(0).latest().featureTagRes());
        assertTrue(groups.get(0).older().isEmpty());
    }

    private static AiModel model(String id) {
        return new AiModel(id, id, null, null, Set.of(), false, AiModelCategory.REALTIME);
    }
}
