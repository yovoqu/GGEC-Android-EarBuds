package com.yovo.biz_agent.model.tool;

/** 工具三级风险分类（纵深安全治理）。 */
public enum ToolRiskTier {
    /** 只读查询，自动放行 + 审计日志。 */
    TIER_0_READ_ONLY,
    /** 状态变更/权限感知，自动放行 + 权限核验 + 审计轨迹。 */
    TIER_1_STATE_MUTATING,
    /** 高危或破坏性外部动作，强制触发 HITL 人工审批挂起。 */
    TIER_2_CONSEQUENTIAL_HITL
}
