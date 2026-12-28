package com.ggec.iot.ui.ai.settings;

import androidx.annotation.NonNull;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.model.AiModel;
import com.ggec.iot.domain.ai.model.AiModelFeature;
import com.ggec.iot.domain.ai.policy.VoiceModelPolicy;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 语音模型分组与能力标签投影器（纯函数）：
 * <ul>
 *   <li>分组与排序完全委托给领域唯一真相 {@link VoiceModelPolicy#groupAndRankRealtime(List)}，
 *       确保设置页第一组首项与拉取后默认选中的模型严格一致（功能全面的最新旗舰模型置顶）；</li>
 *   <li>将每个模型的权威能力集合投影为简洁标签资源（视觉 / 工具 / 推理 / 全双工）。</li>
 * </ul>
 */
public final class VoiceModelGrouper {

    private VoiceModelGrouper() {
    }

    /** 将拉取到的实时语音模型按系列分组、按功能全面最新优先排序，并附带简洁能力标签。 */
    @NonNull
    public static List<AiSettingsUiState.VoiceModelGroup> group(@NonNull List<AiModel> models) {
        if (models.isEmpty()) {
            return List.of();
        }
        List<VoiceModelPolicy.RankedFamily> families = VoiceModelPolicy.groupAndRankRealtime(models);
        List<AiSettingsUiState.VoiceModelGroup> result = new ArrayList<>(families.size());
        for (VoiceModelPolicy.RankedFamily family : families) {
            AiSettingsUiState.VoiceModelOption latest = toOption(family.latest().model());
            List<AiSettingsUiState.VoiceModelOption> older = new ArrayList<>(
                    Math.max(0, family.members().size() - 1));
            for (int i = 1; i < family.members().size(); i++) {
                older.add(toOption(family.members().get(i).model()));
            }
            result.add(new AiSettingsUiState.VoiceModelGroup(family.familyKey(), latest, older));
        }
        return List.copyOf(result);
    }

    /** 将模型有效能力集合投影为固定顺序的简洁标签资源列表。 */
    @NonNull
    public static List<Integer> featureTagRes(@NonNull AiModel model) {
        Set<AiModelFeature> features = VoiceModelPolicy.effectiveFeatures(model);
        if (features.isEmpty()) {
            return List.of();
        }
        List<Integer> tags = new ArrayList<>(4);
        if (features.contains(AiModelFeature.VISION)) {
            tags.add(R.string.ai_model_feature_vision);
        }
        if (features.contains(AiModelFeature.TOOLS)) {
            tags.add(R.string.ai_model_feature_tools);
        }
        if (features.contains(AiModelFeature.REASONING)) {
            tags.add(R.string.ai_model_feature_reasoning);
        }
        if (features.contains(AiModelFeature.NATIVE_FULL_DUPLEX)) {
            tags.add(R.string.ai_model_feature_full_duplex);
        }
        return List.copyOf(tags);
    }

    @NonNull
    private static AiSettingsUiState.VoiceModelOption toOption(@NonNull AiModel model) {
        return new AiSettingsUiState.VoiceModelOption(model.id(), featureTagRes(model));
    }
}
