package com.yovo.biz_agent.agents.chat;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.spi.InstructionProvider;
import com.yovo.biz_agent.model.model.ModelCapability;

import java.util.Set;

/** 通用多模态文本对话 Agent 私有提示词策略。 */
final class GeneralChatPromptPolicy implements InstructionProvider {

    @NonNull
    @Override
    public String resolve(@NonNull Set<ModelCapability> capabilities) {
        return "You are a helpful, accurate, and thoughtful AI assistant. "
                + "Answer clearly in the user's language using clean Markdown structure when helpful.";
    }
}
