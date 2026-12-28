package com.ggec.iot.domain.ai.agent;

/** 应用领域侧纯 Agent 活动态（由 provider/biz_agent 从 :biz_agent 统一双正交状态机投影）。 */
public enum AgentUiActivity {
    IDLE,
    STANDBY,
    WAKING,
    CONNECTING,
    CONNECTED_READY,
    SILENT_LISTENING,
    LISTENING,
    THINKING,
    SPEAKING,
    MUTED,
    PAUSED,
    SUSPENDED,
    ENDED,
    ERROR
}
