package com.yovo.biz_agent.spi;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * 独立特性 Agent 插件契约（每个 agents/<feature>/ 垂直包只实现此接口，零互相依赖）。
 */
public interface AgentPlugin {

    @NonNull
    AgentSpec spec();

    /** 仅 REALTIME_STREAM 范式可选提供特性实时行为钩子。 */
    @NonNull
    default RealtimeBehaviorHook realtimeBehavior() {
        return RealtimeBehaviorHook.DEFAULT;
    }

    /** 仅 BACKGROUND_WORKFLOW 范式提供确定性有向状态图。 */
    @Nullable
    default WorkflowGraph workflowGraph() {
        return null;
    }

    /** 仅 BACKGROUND_WORKFLOW 范式可选提供强类型 Superstep 工作流定义。 */
    @Nullable
    default WorkflowDefinition workflowDefinition() {
        return null;
    }
}
