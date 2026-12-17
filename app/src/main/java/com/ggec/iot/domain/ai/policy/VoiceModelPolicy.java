package com.ggec.iot.domain.ai.policy;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.model.AiModel;
import com.ggec.iot.domain.ai.model.AiModelCategory;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 语音通信用哪些模型：只留能接实时<b>双向对话</b>会话的那些。
 *
 * <p>服务商 {@code /v1/models} 返回的是整个账号目录（聊天、向量、语音合成、图像……），
 * 即便同属 {@code realtime} 类，也包含仅用于单向转写/朗读/翻译的专用模型（如
 * {@code transcribe}/{@code whisper}/{@code asr}/{@code stt}/{@code tts}/{@code translate}）。
 * 这个判断属于领域策略，不属于数据网关或设置读取：拉取与缓存读取统一收口于此。</p>
 */
public final class VoiceModelPolicy {

    private static final Set<String> NON_CONVERSATIONAL_TOKENS = Set.of(
            "transcribe", "whisper", "asr", "stt", "tts", "translate", "livetranslate");

    /** 原始列表 → 实时对话语音可用的模型；顺序保持调用方给的顺序。 */
    @NonNull
    public List<AiModel> realtimeOnly(@NonNull List<AiModel> models) {
        return conversationalRealtime(models);
    }

    /** 过滤出适合实时语音对话的 {@link AiModelCategory#REALTIME} 模型，保持原有顺序。 */
    @NonNull
    public static List<AiModel> conversationalRealtime(@NonNull List<AiModel> models) {
        List<AiModel> usable = new ArrayList<>(models.size());
        for (AiModel model : models) {
            if (isConversationalVoiceModel(model)) {
                usable.add(model);
            }
        }
        return List.copyOf(usable);
    }

    /** 判断模型是否为可用于双向对话的实时语音模型。 */
    public static boolean isConversationalVoiceModel(@Nullable AiModel model) {
        if (model == null || model.category() != AiModelCategory.REALTIME) {
            return false;
        }
        String lower = model.id().toLowerCase(Locale.ROOT);
        int tokenStart = -1;
        for (int i = 0; i <= lower.length(); i++) {
            boolean isAlnum = i < lower.length()
                    && ((lower.charAt(i) >= 'a' && lower.charAt(i) <= 'z')
                    || (lower.charAt(i) >= '0' && lower.charAt(i) <= '9'));
            if (isAlnum) {
                if (tokenStart < 0) {
                    tokenStart = i;
                }
            } else if (tokenStart >= 0) {
                String token = lower.substring(tokenStart, i);
                if (NON_CONVERSATIONAL_TOKENS.contains(token)) {
                    return false;
                }
                tokenStart = -1;
            }
        }
        return true;
    }
}
