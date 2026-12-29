package com.yovo.biz_agent.model.workflow;

/** 工作流运行实例顶级状态机（Superstep + HITL + Saga）。 */
public enum WorkflowRunState {
    /** 已创建并校验通过，尚未推进首个 Superstep。 */
    CREATED,
    /** 正在逐 Superstep 调度执行活跃节点集合。 */
    RUNNING,
    /** 被外部 pause(runId) 主动暂停，已原子落盘且未触发 Saga 补偿，等待 resumePaused(runId) 续跑。 */
    PAUSED,
    /** 节点触发一等 interrupt()，已原子落盘并等待外部 Command.Resume。 */
    SUSPENDED_FOR_INPUT,
    /** 节点重试耗尽或取消且开启 Saga 回滚，正在逆序执行补偿栈。 */
    COMPENSATING,
    /** Saga 逆序补偿栈全部执行成功。 */
    COMPENSATED,
    /** Saga 逆序补偿过程中发生失败或超时，保留剩余未执行补偿栈供人工或重试恢复。 */
    COMPENSATION_FAILED,
    /** 到达 END 终态节点正常完成。 */
    COMPLETED,
    /** 发生不可恢复失败或超出 maxSupersteps。 */
    FAILED,
    /** 被 cancel(runId) 级联中断取消。 */
    CANCELLED;

    public boolean isTerminal() {
        return this == COMPLETED
                || this == COMPENSATED
                || this == COMPENSATION_FAILED
                || this == FAILED
                || this == CANCELLED;
    }
}
