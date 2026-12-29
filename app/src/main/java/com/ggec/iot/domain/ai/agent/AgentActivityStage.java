package com.ggec.iot.domain.ai.agent;

/**
 * 会话回合的强类型细粒度过程活动阶段（纯领域模型，跨通话、悬浮球与文本聊天统一消费）。
 */
public enum AgentActivityStage {
    IDLE,
    LISTENING,
    UPLOADING_MEDIA,
    TRANSCRIBING,
    ARBITRATING,
    PREPARING_CONTEXT,
    THINKING_FAST,
    REASONING_DEEP,
    EXECUTING_TOOL,
    AWAITING_APPROVAL,
    READING_RESOURCE,
    DELEGATING,
    HANDING_OFF,
    STREAMING_TEXT,
    SPEAKING,
    DRAINING_PLAYBACK
}
