package com.yovo.biz_agent.model.tool;

/**
 * 工具实时调度执行级别（对应大小脑 System 1 / System 2 执行语义）。
 */
public enum ToolExecutionClass {
    /** 极速反射内联工具（<50ms，纯本地控制或内存查询，绝不阻塞语音热路径） */
    REFLEX_INLINE,
    /** 回合绑定交互工具（100ms–5s，挂起当前回合至 TOOL_EXECUTING，回填结果后继续生成） */
    INTERACTIVE_TURN,
    /** 后台异步慢工具（立即向 System 1 返回已受理，交由 System 2 后台执行并回注） */
    ASYNC_BACKGROUND
}
