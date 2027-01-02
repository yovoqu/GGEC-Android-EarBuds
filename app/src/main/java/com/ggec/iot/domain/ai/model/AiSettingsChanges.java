package com.ggec.iot.domain.ai.model;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.voice.VoiceTurnPolicy;

import java.util.Objects;
import java.util.function.UnaryOperator;

/**
 * 对 {@link AiSettings} 的一组纯变更函数。
 *
 * <p>设置页的"本地先落地"和"节流后落盘"必须应用同一份规则，否则会出现
 * "界面成功、磁盘拒绝"的两套行为。这里把每条配置变更集中成纯函数，视图模型只负责
 * 组合与调度，仓库只负责执行；不再为每个字段各留一个只做 {@code repository.update}
 * 的用例包装。</p>
 *
 * <p>密钥不在这里：明文与"已配置"标记必须在同一个仓库方法里成对提交，
 * 所以它们是 {@code AiSettingsRepository#savePlatform} / {@code #saveVoiceKey}，
 * 不是这里的一条纯变更。</p>
 */
public final class AiSettingsChanges {

    private AiSettingsChanges() {
    }

    @NonNull
    public static UnaryOperator<AiSettings> systemPrompt(@NonNull String prompt) {
        return settings -> {
            AiChatPreferences next = settings.preferences().withSystemPrompt(prompt);
            if (next.systemPrompt().length() > AiChatPreferences.MAX_SYSTEM_PROMPT_LENGTH) {
                throw new AiValidationException(AiValidationError.PROMPT_TOO_LONG);
            }
            return settings.withPreferences(next);
        };
    }

    /** 设置页切分段：写的是设置文档里的视图偏好，不碰任何请求参数。 */
    @NonNull
    public static UnaryOperator<AiSettings> settingsMode(@NonNull AiInteractionMode mode) {
        Objects.requireNonNull(mode, "mode");
        return settings -> settings.withPreferences(
                settings.preferences().withLastSettingsMode(mode));
    }

    @NonNull
    public static UnaryOperator<AiSettings> voiceModel(@NonNull AiVoiceModel model) {
        return settings -> settings.withVoice(settings.voice().withModel(model));
    }

    /** 空串恢复官方地址；非法地址抛 {@link IllegalArgumentException}。 */
    @NonNull
    public static UnaryOperator<AiSettings> voiceBaseUrl(@NonNull String baseUrl) {
        return settings -> settings.withVoice(settings.voice().withBaseUrl(baseUrl));
    }

    /** 仅修改指定服务商的接口地址，不改变当前活跃服务商。 */
    @NonNull
    public static UnaryOperator<AiSettings> voiceBaseUrl(@NonNull AiVoiceModel owner,
                                                         @NonNull String baseUrl) {
        Objects.requireNonNull(owner, "owner");
        return settings -> settings.withVoice(settings.voice().withBaseUrlFor(owner, baseUrl));
    }

    /** 只在已拉取的模型列表里选；不在列表里抛 {@link IllegalArgumentException}。 */
    @NonNull
    public static UnaryOperator<AiSettings> voiceRealtimeModel(@NonNull String modelId) {
        return settings -> settings.withVoice(settings.voice().withRealtimeModel(modelId));
    }

    /** 仅修改指定服务商的实时模型，不改变当前活跃服务商。 */
    @NonNull
    public static UnaryOperator<AiSettings> voiceRealtimeModel(@NonNull AiVoiceModel owner,
                                                               @NonNull String modelId) {
        Objects.requireNonNull(owner, "owner");
        return settings -> settings.withVoice(settings.voice().withRealtimeModelFor(owner, modelId));
    }

    @NonNull
    public static UnaryOperator<AiSettings> voiceTurnPolicy(@NonNull VoiceTurnPolicy turnPolicy) {
        Objects.requireNonNull(turnPolicy, "turnPolicy");
        return settings -> settings.withVoice(settings.voice().withTurnPolicy(turnPolicy));
    }

    @NonNull
    public static UnaryOperator<AiSettings> voiceMessageTiming(
            boolean wearableProfile,
            @NonNull AiMessageTiming timing) {
        Objects.requireNonNull(timing, "timing");
        return settings -> settings.withVoice(
                settings.voice().withMessageTimingForWearable(wearableProfile, timing));
    }

    @NonNull
    public static UnaryOperator<AiSettings> showUserBubbleWithReply(boolean enabled) {
        return settings -> settings.withPreferences(
                settings.preferences().withShowUserBubbleWithReply(enabled));
    }

    @NonNull
    public static UnaryOperator<AiSettings> processDisplayMode(@NonNull AiProcessDisplayMode mode) {
        Objects.requireNonNull(mode, "mode");
        return settings -> settings.withPreferences(
                settings.preferences().withProcessDisplayMode(mode));
    }

    @NonNull
    public static UnaryOperator<AiSettings> companionPreferences(@NonNull AiCompanionPreferences next) {
        Objects.requireNonNull(next, "next");
        return settings -> settings.withCompanionPreferences(next);
    }
}
