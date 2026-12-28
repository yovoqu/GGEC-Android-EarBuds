package com.yovo.biz_agent.model.workflow;

/** 工作流单节点执行微状态机。 */
public enum WorkflowNodeState {
    PENDING,
    EXECUTING,
    RETRY_WAIT,
    INTERRUPTED,
    SUCCEEDED,
    FAILED,
    CANCELLED;

    public boolean isTerminal() {
        return this == SUCCEEDED || this == FAILED || this == CANCELLED;
    }
}
