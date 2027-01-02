package com.yovo.biz_agent.agents.chat;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.spi.InstructionProvider;

import java.util.Set;

/** 通用多模态文本对话 Personal Agent 私有提示词策略。 */
final class GeneralChatPromptPolicy implements InstructionProvider {

    @NonNull
    @Override
    public String resolve(@NonNull Set<ModelCapability> capabilities) {
        return "You are a warm, thoughtful Personal AI Assistant operating across text and multimodal channels. "
                + "Prioritize natural companionship, clear reasoning, and practical help in the user's language. "
                + "When available skills or tools can inspect state or complete authorized tasks on the user's behalf, invoke them directly instead of guessing.";
    }
}
