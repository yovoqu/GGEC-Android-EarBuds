package com.yovo.biz_agent.model.policy;

/**
 * 统一策略治理引擎的评估阶段（覆盖用户输入、工具入参/出参、模型输出、模型路由、工作流节点与 MCP 反向请求）。
 */
public enum PolicyPhase {
    INPUT,
    TOOL_INPUT,
    TOOL_OUTPUT,
    MODEL_OUTPUT,
    MODEL_ROUTE,
    WORKFLOW_NODE,
    MCP_REVERSE_REQUEST
}
