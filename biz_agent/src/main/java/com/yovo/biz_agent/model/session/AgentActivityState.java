package com.yovo.biz_agent.model.session;

/** 公共运行时活动态（零具体 Agent 或 UI 耦合，由 UI 层结合 visualStreamActive 投影）。 */
public enum AgentActivityState {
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
