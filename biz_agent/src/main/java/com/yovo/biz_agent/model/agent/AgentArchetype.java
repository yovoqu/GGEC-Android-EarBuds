package com.yovo.biz_agent.model.agent;

/** Agent 三大执行范式。 */
public enum AgentArchetype {
    /** 持久化双向流（BIDI 音视频实时交互）。 */
    REALTIME_STREAM,
    /** 请求-响应流式（SSE + ReAct 工具循环）。 */
    TURN_BASED,
    /** 确定性有向状态图 + 断点 Checkpointer 流水线。 */
    BACKGROUND_WORKFLOW
}
