package com.yovo.biz_agent.model.session;

/** Agent 运行实例生命周期态。 */
public enum AgentLifecycleState {
    REGISTERED,
    INITIALIZING,
    ACTIVE,
    SUSPENDED,
    DRAINING,
    STOPPED,
    FAILED
}
