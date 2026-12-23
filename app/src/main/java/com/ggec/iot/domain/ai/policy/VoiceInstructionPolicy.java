package com.ggec.iot.domain.ai.policy;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * 语音实时通话的通用领域策略（与具体模型/厂商完全解耦）。
 *
 * <p>仅负责跨服务商一致的产品级默认系统提示词；具体厂商模型方言与能力协商归属 {@code lib_ai}。</p>
 */
public final class VoiceInstructionPolicy {

    /** 通用产品级语音助手指令（跨服务商一致）。 */
    public static final String DEFAULT_VOICE_INSTRUCTIONS =
            "You are a helpful voice assistant on a phone. Speak briefly and clearly in the user's language.";

    private VoiceInstructionPolicy() {
    }

    /** 若用户配置了自定义系统提示词则优先使用，空白则回退产品默认指令。 */
    @NonNull
    public static String resolveInstructions(@Nullable String rawInstructions) {
        if (rawInstructions == null) {
            return DEFAULT_VOICE_INSTRUCTIONS;
        }
        String trimmed = rawInstructions.trim();
        return trimmed.isEmpty() ? DEFAULT_VOICE_INSTRUCTIONS : trimmed;
    }
}
