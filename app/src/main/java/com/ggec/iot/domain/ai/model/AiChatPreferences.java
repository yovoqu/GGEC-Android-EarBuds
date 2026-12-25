package com.ggec.iot.domain.ai.model;

import java.util.Objects;

/**
 * 对话偏好：系统提示词、"要不要显示思考过程"、"悬浮球是否同时显示用户消息"，以及设置页最后停留的分段。
 */
public record AiChatPreferences(
        String systemPrompt,
        /** 推理型模型返回的思考内容要不要在气泡里展开。 */
        boolean showReasoning,
        /** 悬浮球对话时是否同时上下显示用户消息气泡与助手回复气泡（默认开启）。 */
        boolean showUserBubbleWithReply,
        /** 设置页上次停在哪个分段。 */
        AiInteractionMode lastSettingsMode) {

    public static final String DEFAULT_SYSTEM_PROMPT =
            "你是 GGEC 耳机的 AI 助手，熟悉蓝牙耳机的连接、配对、音效、降噪、续航和日常使用，也可以回答其他问题。"
                    + "请使用简体中文，回答简洁清晰；需要步骤时使用有序列表。";
    public static final int MAX_SYSTEM_PROMPT_LENGTH = 4000;

    public static final AiChatPreferences DEFAULT = new AiChatPreferences(
            DEFAULT_SYSTEM_PROMPT, false, true, AiInteractionMode.defaultMode());

    public AiChatPreferences {
        Objects.requireNonNull(systemPrompt, "systemPrompt");
        Objects.requireNonNull(lastSettingsMode, "lastSettingsMode");
    }

    public AiChatPreferences withSystemPrompt(String systemPrompt) {
        return new AiChatPreferences(systemPrompt, showReasoning, showUserBubbleWithReply, lastSettingsMode);
    }

    public AiChatPreferences withShowReasoning(boolean showReasoning) {
        return new AiChatPreferences(systemPrompt, showReasoning, showUserBubbleWithReply, lastSettingsMode);
    }

    public AiChatPreferences withShowUserBubbleWithReply(boolean showUserBubbleWithReply) {
        return new AiChatPreferences(systemPrompt, showReasoning, showUserBubbleWithReply, lastSettingsMode);
    }

    public AiChatPreferences withLastSettingsMode(AiInteractionMode lastSettingsMode) {
        return new AiChatPreferences(systemPrompt, showReasoning, showUserBubbleWithReply, lastSettingsMode);
    }
}
