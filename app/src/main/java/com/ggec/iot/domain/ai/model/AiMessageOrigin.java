package com.ggec.iot.domain.ai.model;

/**
 * 显式消息溯源通道，用于严格隔离正常对话、工具执行、主动陪伴提醒与慢脑洞见。
 */
public enum AiMessageOrigin {
    CONVERSATION,
    TOOL_EXECUTION,
    PROACTIVE_COMPANION,
    SYSTEM2_INSIGHT
}
