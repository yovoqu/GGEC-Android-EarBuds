package com.yovo.lib_ai.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * OpenAI Live Sessions（{@code /v1/live/sessions}，适用 {@code gpt-live-1 / 1.1 / 1.2}）专属会话参数。
 *
 * <p>严格遵循 OpenAI 官方 Live API 规范：
 * <ul>
 *   <li>{@link SpeechEagerness}：控制全双工插话与抢答积极度（{@code low / medium / high}）；</li>
 *   <li>{@link DelegationMode}：控制后台推理与工具委派方式（{@code CLIENT} 由客户端/宿主接管，
 *       {@code RESPONSES} 由 OpenAI 托管 Responses 模型接管，{@code NONE} 纯语音直聊）。</li>
 * </ul>
 * </p>
 */
public record YoLiveSessionOptions(
        @Nullable SpeechEagerness speechEagerness,
        @NonNull DelegationMode delegationMode,
        @Nullable String responsesModel,
        @Nullable String responsesInstructions) {

    public enum SpeechEagerness {
        LOW("low"),
        MEDIUM("medium"),
        HIGH("high");

        private final String wireValue;

        SpeechEagerness(@NonNull String wireValue) {
            this.wireValue = wireValue;
        }

        @NonNull
        public String wireValue() {
            return wireValue;
        }
    }

    public enum DelegationMode {
        NONE,
        CLIENT,
        RESPONSES
    }

    public YoLiveSessionOptions {
        Objects.requireNonNull(delegationMode, "delegationMode");
        if (delegationMode == DelegationMode.RESPONSES
                && (responsesModel == null || responsesModel.isBlank())) {
            throw new IllegalArgumentException("responsesModel is required when delegationMode is RESPONSES");
        }
    }

    /** 推荐默认：客户端委派（{@code delegation.type = "client"}）+ 中等抢答积极度。 */
    @NonNull
    public static YoLiveSessionOptions clientDelegation() {
        return new YoLiveSessionOptions(SpeechEagerness.MEDIUM, DelegationMode.CLIENT, null, null);
    }

    @NonNull
    public static YoLiveSessionOptions clientDelegation(@Nullable SpeechEagerness eagerness) {
        return new YoLiveSessionOptions(eagerness, DelegationMode.CLIENT, null, null);
    }

    @NonNull
    public static YoLiveSessionOptions responsesDelegation(
            @NonNull String responsesModel,
            @Nullable String responsesInstructions,
            @Nullable SpeechEagerness eagerness) {
        return new YoLiveSessionOptions(eagerness, DelegationMode.RESPONSES, responsesModel, responsesInstructions);
    }

    @NonNull
    public static YoLiveSessionOptions standalone(@Nullable SpeechEagerness eagerness) {
        return new YoLiveSessionOptions(eagerness, DelegationMode.NONE, null, null);
    }
}
