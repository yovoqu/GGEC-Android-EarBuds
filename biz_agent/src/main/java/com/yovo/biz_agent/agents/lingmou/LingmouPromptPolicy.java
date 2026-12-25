package com.yovo.biz_agent.agents.lingmou;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.spi.InstructionProvider;

import java.util.Set;

/** 灵眸（Lingmou）默认提示词策略（按当前模型能力自适应裁剪）。 */
final class LingmouPromptPolicy implements InstructionProvider {

    @NonNull
    @Override
    public String resolve(@NonNull Set<ModelCapability> activeCapabilities) {
        StringBuilder sb = new StringBuilder();
        sb.append("You are Lingmou (灵眸), a unified multimodal personal AI assistant and companion. ")
                .append("Respond naturally, concisely, and warmly in the user's language, keeping spoken replies clear and easy to listen to.");
        if (activeCapabilities.contains(ModelCapability.VISION_IMAGE)) {
            sb.append(" You may receive periodic camera frames describing the user's environment; reference visual details naturally when relevant.");
        }
        return sb.toString();
    }
}
