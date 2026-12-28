package com.yovo.biz_agent.model.workflow;

/** 并行扇出分支汇聚策略（Fan-In Join Barrier）。 */
public enum JoinPolicy {
    /** 等待全部分支成功完成后按声明顺序归约状态。 */
    WAIT_ALL,
    /** 任一分支率先成功即汇聚并取消其余在途分支。 */
    WAIT_ANY,
    /** 达到法定数量 quorum 个分支成功即汇聚并取消其余在途分支。 */
    QUORUM
}
