package com.yovo.biz_agent.model.session;

/**
 * 单次工具调用对外收敛的强类型生命周期状态（收敛内部 16 态引擎细粒度状态，供快脑实时流、慢脑循环与外部调用方共享）。
 */
public enum ToolTraceStatus {
    /** 参数校验、策略与熔断前置检查中。 */
    PREPARING,
    /** 命中高风险策略，挂起等待人工审批。 */
    AWAITING_APPROVAL,
    /** 工具已派发并正在执行。 */
    EXECUTING,
    /** 幂等瞬态失败后退避重试中。 */
    RETRYING,
    /** 工具已转交后台异步循环继续执行。 */
    DISPATCHED_BACKGROUND,
    /** 工具执行成功并返回结果。 */
    COMPLETED,
    /** 工具执行失败或被策略/护栏拒绝。 */
    FAILED,
    /** 工具执行因打断、会话关闭或取消而中止。 */
    CANCELLED;

    public boolean isActive() {
        return this == PREPARING
                || this == AWAITING_APPROVAL
                || this == EXECUTING
                || this == RETRYING;
    }

    public boolean isTerminal() {
        return !isActive();
    }
}
