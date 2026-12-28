package com.yovo.biz_agent.model.tool;

/**
 * 单次工具调用全生命周期状态机（Tool Engine 05）。
 */
public enum ToolInvocationState {
    /** 已由批次调度器受理 */
    RECEIVED,
    /** 工具未注册、策略禁止或越权拒绝 */
    POLICY_DENIED,
    /** 正在执行 JSON Schema 参数校验 */
    VALIDATING,
    /** 参数语法或 Schema 校验失败（已生成结构化自纠正提示） */
    SCHEMA_ERROR,
    /** 正在检查熔断器与令牌桶限流 */
    CIRCUIT_CHECK,
    /** 熔断打开或触发限流快速失败 */
    FAST_FAILED,
    /** 正在评估 HITL 风险等级与会话策略缓存 */
    HITL_EVAL,
    /** 已生成审批票据，等待人类审批 */
    AWAITING_HUMAN,
    /** 人类拒绝、命中 DENY_ALWAYS 或审批超时默认安全拒签 */
    HUMAN_REJECTED,
    /** 工具执行器正在执行 */
    EXECUTING,
    /** 幂等工具遇到瞬态错误，等待指数退避重试 */
    RETRY_BACKOFF,
    /** 正在执行脱敏、输出护栏与大结果卸载检查 */
    POST_PROCESSING,
    /** 执行成功且大结果已卸载至 ArtifactSpillPort */
    SPILLED_SUCCESS,
    /** 执行成功且结果已直接返回 */
    SUCCEEDED,
    /** 执行异常、超时或输出护栏阻断 */
    EXEC_FAILED,
    /** 父级 Run 或会话取消 */
    CANCELLED;

    public boolean isTerminal() {
        return switch (this) {
            case POLICY_DENIED,
                    SCHEMA_ERROR,
                    FAST_FAILED,
                    HUMAN_REJECTED,
                    SPILLED_SUCCESS,
                    SUCCEEDED,
                    EXEC_FAILED,
                    CANCELLED -> true;
            case RECEIVED,
                    VALIDATING,
                    CIRCUIT_CHECK,
                    HITL_EVAL,
                    AWAITING_HUMAN,
                    EXECUTING,
                    RETRY_BACKOFF,
                    POST_PROCESSING -> false;
        };
    }

    public boolean isSuccess() {
        return this == SUCCEEDED || this == SPILLED_SUCCESS;
    }
}
