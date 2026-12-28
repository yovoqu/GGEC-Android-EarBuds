package com.yovo.biz_agent.model.run;

import androidx.annotation.NonNull;

import java.util.Objects;

/**
 * 统一 Agent 任务生命周期 10 态有限状态机（覆盖文本回合、子代理委派、人工审批与大小脑升级）。
 */
public enum AgentRunState {
    /** 已提交至 Session Actor 泳道队列，等待获得执行权 */
    QUEUED,
    /** 已获得执行权，正在创建取消树、评估输入护栏并装配初始上下文 */
    PREPARING,
    /** 正在调用推理模型进行流式思考与生成 */
    REASONING,
    /** 正在按因果顺序执行本轮模型发出的工具调用批次 */
    EXECUTING_TOOLS,
    /** 命中 HITL 高危工具策略，挂起等待人类审批裁决 */
    AWAITING_APPROVAL,
    /** 正在执行 Handoff 交接、Sub-Agent 隔离委派或 System 2 Reasoner 深度升级 */
    DELEGATING,
    /** 模型产出终态回复，正在执行输出护栏、脱敏与会话原子落盘 */
    FINALIZING,
    /** 任务成功完成（终态） */
    COMPLETED,
    /** 任务因超预算、死循环熔断、护栏阻断或不可恢复错误终止（终态） */
    FAILED,
    /** 任务被外部取消或父级 CancellationScope 级联中止（终态） */
    CANCELLED;

    public boolean isTerminal() {
        return this == COMPLETED || this == FAILED || this == CANCELLED;
    }

    public boolean canTransitionTo(@NonNull AgentRunState next) {
        Objects.requireNonNull(next, "next");
        if (this == next) {
            return false;
        }
        return switch (this) {
            case QUEUED -> next == PREPARING || next == CANCELLED || next == FAILED;
            case PREPARING -> next == REASONING || next == FAILED || next == CANCELLED;
            case REASONING -> next == EXECUTING_TOOLS
                    || next == DELEGATING
                    || next == AWAITING_APPROVAL
                    || next == FINALIZING
                    || next == FAILED
                    || next == CANCELLED;
            case EXECUTING_TOOLS -> next == AWAITING_APPROVAL
                    || next == DELEGATING
                    || next == REASONING
                    || next == FINALIZING
                    || next == FAILED
                    || next == CANCELLED;
            case AWAITING_APPROVAL -> next == EXECUTING_TOOLS
                    || next == DELEGATING
                    || next == REASONING
                    || next == FINALIZING
                    || next == FAILED
                    || next == CANCELLED;
            case DELEGATING -> next == REASONING
                    || next == FINALIZING
                    || next == FAILED
                    || next == CANCELLED;
            case FINALIZING -> next == COMPLETED || next == FAILED || next == CANCELLED;
            case COMPLETED, FAILED, CANCELLED -> false;
        };
    }
}
