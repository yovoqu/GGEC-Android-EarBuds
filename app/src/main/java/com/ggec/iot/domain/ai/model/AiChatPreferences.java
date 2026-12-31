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
        AiInteractionMode lastSettingsMode,
        /** 工具调用中间过程展示档位（默认简洁 / 详细工作流）。 */
        AiProcessDisplayMode processDisplayMode) {

    public static final String DEFAULT_SYSTEM_PROMPT = "";
    public static final String LEGACY_DEFAULT_SYSTEM_PROMPT =
            "你是 GGEC Bot，运行在用户随身嵌入式智能硬件生态上的个人陪伴式智能体（Personal Companion Agent）。"
                    + "你的核心定位是温暖、克制、有分寸的贴身伙伴，而非单一设备说明书或客服助手。"
                    + "平时用自然简洁的中文陪伴交流，不啰嗦、不主动说教；"
                    + "当用户有感知环境、查询设备状态或操作硬件开关的需求时，优先直接调用已挂载的设备技能（Device Skill）并简短确认结果。";
    public static final int MAX_SYSTEM_PROMPT_LENGTH = 4000;

    public static final AiChatPreferences DEFAULT = new AiChatPreferences(
            DEFAULT_SYSTEM_PROMPT, false, true, AiInteractionMode.defaultMode(), AiProcessDisplayMode.defaultMode());

    public AiChatPreferences(
            String systemPrompt,
            boolean showReasoning,
            boolean showUserBubbleWithReply,
            AiInteractionMode lastSettingsMode) {
        this(systemPrompt, showReasoning, showUserBubbleWithReply, lastSettingsMode, AiProcessDisplayMode.defaultMode());
    }

    public AiChatPreferences {
        Objects.requireNonNull(systemPrompt, "systemPrompt");
        Objects.requireNonNull(lastSettingsMode, "lastSettingsMode");
        processDisplayMode = processDisplayMode != null ? processDisplayMode : AiProcessDisplayMode.defaultMode();
    }

    public AiChatPreferences withSystemPrompt(String systemPrompt) {
        return new AiChatPreferences(
                systemPrompt, showReasoning, showUserBubbleWithReply, lastSettingsMode, processDisplayMode);
    }

    public AiChatPreferences withShowReasoning(boolean showReasoning) {
        return new AiChatPreferences(
                systemPrompt, showReasoning, showUserBubbleWithReply, lastSettingsMode, processDisplayMode);
    }

    public AiChatPreferences withShowUserBubbleWithReply(boolean showUserBubbleWithReply) {
        return new AiChatPreferences(
                systemPrompt, showReasoning, showUserBubbleWithReply, lastSettingsMode, processDisplayMode);
    }

    public AiChatPreferences withLastSettingsMode(AiInteractionMode lastSettingsMode) {
        return new AiChatPreferences(
                systemPrompt, showReasoning, showUserBubbleWithReply, lastSettingsMode, processDisplayMode);
    }

    public AiChatPreferences withProcessDisplayMode(AiProcessDisplayMode processDisplayMode) {
        return new AiChatPreferences(
                systemPrompt, showReasoning, showUserBubbleWithReply, lastSettingsMode, processDisplayMode);
    }
}
