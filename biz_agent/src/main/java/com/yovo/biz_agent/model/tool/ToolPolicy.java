package com.yovo.biz_agent.model.tool;

import androidx.annotation.NonNull;

import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

/**
 * 基于四维工具分类的声明式可见性裁决策略（零具体设备/视觉字符串硬编码）。
 */
public record ToolPolicy(
        @NonNull Set<ToolCategory> allowedCategories,
        @NonNull Set<ToolExecutionClass> allowedExecutionClasses,
        @NonNull ToolRiskTier maxRiskTier,
        @NonNull Set<String> deniedToolNames,
        int maxToolRoundsPerTurn) {

    /** 全能力个人智能体策略：开放全部 7 大工具域与 3 级执行调度，高危动作走 HITL 审批。 */
    public static final ToolPolicy PERSONAL_AGENT_FULL = new ToolPolicy(
            EnumSet.allOf(ToolCategory.class),
            EnumSet.allOf(ToolExecutionClass.class),
            ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL,
            Set.of(),
            8);

    /** 标准多轮对话助手策略：开放只读/常规状态修改域，不含直接外设控制。 */
    public static final ToolPolicy CONVERSATIONAL_STANDARD = new ToolPolicy(
            EnumSet.of(
                    ToolCategory.COGNITION_MEMORY,
                    ToolCategory.MEDIA_PERCEPTION,
                    ToolCategory.ENDPOINT_TELEMETRY,
                    ToolCategory.PERSONAL_DATA,
                    ToolCategory.EXTERNAL_SERVICE,
                    ToolCategory.AGENT_ORCHESTRATION),
            EnumSet.allOf(ToolExecutionClass.class),
            ToolRiskTier.TIER_1_STATE_MUTATING,
            Set.of(),
            8);

    /** 严格只读安全策略。 */
    public static final ToolPolicy READ_ONLY_SAFE = new ToolPolicy(
            EnumSet.allOf(ToolCategory.class),
            EnumSet.of(ToolExecutionClass.REFLEX_INLINE, ToolExecutionClass.INTERACTIVE_TURN),
            ToolRiskTier.TIER_0_READ_ONLY,
            Set.of(),
            4);

    /** 禁用全部公共工具（如确定性后台工作流）。 */
    public static final ToolPolicy NONE = new ToolPolicy(
            Set.of(),
            Set.of(),
            ToolRiskTier.TIER_0_READ_ONLY,
            Set.of(),
            0);

    public ToolPolicy {
        allowedCategories = Set.copyOf(Objects.requireNonNull(allowedCategories, "allowedCategories"));
        allowedExecutionClasses = Set.copyOf(Objects.requireNonNull(allowedExecutionClasses, "allowedExecutionClasses"));
        Objects.requireNonNull(maxRiskTier, "maxRiskTier");
        deniedToolNames = Set.copyOf(Objects.requireNonNull(deniedToolNames, "deniedToolNames"));
        maxToolRoundsPerTurn = Math.max(0, maxToolRoundsPerTurn);
    }

    public boolean allows(@NonNull ToolSpec spec) {
        if (deniedToolNames.contains(spec.name())) {
            return false;
        }
        if (!allowedCategories.contains(spec.category())) {
            return false;
        }
        if (!allowedExecutionClasses.contains(spec.executionClass())) {
            return false;
        }
        return spec.riskTier().ordinal() <= maxRiskTier.ordinal();
    }
}
