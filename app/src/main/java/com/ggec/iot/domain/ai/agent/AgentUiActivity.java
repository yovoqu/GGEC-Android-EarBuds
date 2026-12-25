package com.ggec.iot.domain.ai.agent;

/** 应用领域侧纯 Agent 活动态（由 provider/biz_agent 从 :biz_agent 投影）。 */
public enum AgentUiActivity {
    IDLE,
    CONNECTING,
    OBSERVING,
    LISTENING,
    THINKING,
    SPEAKING,
    MUTED,
    SUSPENDED,
    ERROR
}
