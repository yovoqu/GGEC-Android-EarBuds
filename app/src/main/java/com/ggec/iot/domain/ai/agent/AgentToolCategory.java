package com.ggec.iot.domain.ai.agent;

/**
 * 强类型工具语义分类（由内核 {@code ToolSpec} 投影，供 UI 精确展示工具动作，严禁基于工具名做字符串猜测）。
 */
public enum AgentToolCategory {
    COGNITION_MEMORY,
    MEDIA_PERCEPTION,
    ENDPOINT_TELEMETRY,
    ENDPOINT_CONTROL,
    PERSONAL_DATA,
    EXTERNAL_SERVICE,
    AGENT_ORCHESTRATION
}
