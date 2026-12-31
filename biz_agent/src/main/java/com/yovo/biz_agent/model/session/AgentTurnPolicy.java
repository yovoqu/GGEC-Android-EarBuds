package com.yovo.biz_agent.model.session;

/**
 * 实时语音对话的轮次交互与打断策略（面向 Agent 上层会话语义，与底层 AI 模型通道的原生全双工能力严格解耦）：
 * <ul>
 *   <li>{@link #BARGE_IN}：实时打断——助手播报期间允许用户随时开口插话打断；</li>
 *   <li>{@link #TURN_BY_TURN}：一问一答——助手播报期间闭合上行闸门，听完完整回复后再进入下一轮对话。</li>
 * </ul>
 */
public enum AgentTurnPolicy {
    BARGE_IN,
    TURN_BY_TURN
}
