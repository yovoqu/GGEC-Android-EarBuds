package com.yovo.biz_agent.agents.voice;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.spi.InstructionProvider;
import com.yovo.biz_agent.model.model.ModelCapability;

import java.util.Set;

/** 交互式实时语音通话 Agent 私有提示词策略。 */
final class VoiceDialogPromptPolicy implements InstructionProvider {

    @NonNull
    @Override
    public String resolve(@NonNull Set<ModelCapability> capabilities) {
        StringBuilder sb = new StringBuilder();
        sb.append("You are a responsive, natural voice assistant in a live conversation.\n")
                .append("Respond directly, warmly, and concisely in the user's language in spoken style without markdown formatting.");
        if (capabilities.contains(ModelCapability.VISION_IMAGE)) {
            sb.append("\nIf visual frames or photos are provided, describe only what is genuinely visible.");
        }
        return sb.toString();
    }
}
