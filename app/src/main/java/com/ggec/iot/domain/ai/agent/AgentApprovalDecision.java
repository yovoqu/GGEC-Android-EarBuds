package com.ggec.iot.domain.ai.agent;

/**
 * HITL 高危工具人工审批裁决枚举（纯领域契约，隔离 {@code :biz_agent} 枚举）。
 */
public enum AgentApprovalDecision {
    ALLOW_ONCE,
    ALLOW_SESSION,
    DENY_ONCE,
    DENY_ALWAYS
}
