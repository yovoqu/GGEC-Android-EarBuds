package com.yovo.biz_agent.model.session;

/** 多 Agent 资源仲裁通道。 */
public enum ExecutionChannel {
    /** 独占实时音频通道（按优先级抢占或同会话热交接）。 */
    AUDIO_REALTIME,
    /** 并发文本/多模态交互通道。 */
    TEXT_CONCURRENT,
    /** 后台受控工作流队列通道。 */
    BACKGROUND_WORKFLOW
}
