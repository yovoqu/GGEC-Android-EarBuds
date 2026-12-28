package com.yovo.biz_agent.model.tool;

/**
 * HITL 人工审批裁决类型。
 */
public enum ApprovalDecisionKind {
    /** 仅放行本次调用 */
    ALLOW_ONCE,
    /** 本会话内同类工具自动放行 */
    ALLOW_SESSION,
    /** 仅拒绝本次调用 */
    DENY_ONCE,
    /** 本会话内同类工具始终拒绝 */
    DENY_ALWAYS,
    /** 等待超时触发默认安全拒签 */
    TIMED_OUT;

    public boolean isApproved() {
        return this == ALLOW_ONCE || this == ALLOW_SESSION;
    }
}
