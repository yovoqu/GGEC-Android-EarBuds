package com.yovo.biz_agent.model.session;

/**
 * 助手回合认知状态（内核层 3-A · 3 态，对标 LiveKit Agents v1）：
 * <ul>
 *   <li>{@link #IDLE}：助手未在生成或播报（陪伴态静默观察 / 通话态就绪等待均归此态）；</li>
 *   <li>{@link #THINKING}：正在等待云端确认、模型推理生成或执行工具调用（附带 {@code activeToolName}）；</li>
 *   <li>{@link #SPEAKING}：音频流下发及本地硬件队列排空中。</li>
 * </ul>
 */
public enum AgentTurnState {
    IDLE,
    THINKING,
    SPEAKING
}
