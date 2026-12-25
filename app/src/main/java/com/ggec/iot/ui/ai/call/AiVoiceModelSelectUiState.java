package com.ggec.iot.ui.ai.call;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;

import java.util.List;
import java.util.Objects;

/**
 * 语音对话模型选择页的界面状态快照。
 *
 * <p>纯数据记录，不包含领域枚举或视图引用：每行展示服务商名称、当前生效的实时模型与密钥配置状态。</p>
 */
public record AiVoiceModelSelectUiState(
        boolean loaded,
        boolean aiEnabled,
        boolean showUserBubbleWithReply,
        @NonNull List<Option> options) {

    public AiVoiceModelSelectUiState {
        options = List.copyOf(Objects.requireNonNull(options, "options"));
    }

    public record Option(
            @NonNull String id,
            @NonNull String name,
            @NonNull String realtimeModel,
            boolean configured,
            boolean selected,
            @DrawableRes int iconRes) {

        public Option {
            Objects.requireNonNull(id, "id");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(realtimeModel, "realtimeModel");
        }
    }

    @NonNull
    public static AiVoiceModelSelectUiState empty() {
        return new AiVoiceModelSelectUiState(false, true, true, List.of());
    }
}
