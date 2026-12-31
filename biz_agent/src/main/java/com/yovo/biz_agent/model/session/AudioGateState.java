package com.yovo.biz_agent.model.session;

/**
 * 音频上行闸门事实状态（内核层 3-B · 4 态，与 {@link AgentTurnState} 严格正交）：
 * <ul>
 *   <li>{@link #OPEN}：麦克风上行开闸，允许自由收音与云端 VAD；</li>
 *   <li>{@link #HOLDING}：用户显式按住/物理键抢麦采集中（最高优先级，豁免本地门控与一问一答闭麦）；</li>
 *   <li>{@link #GATED}：一问一答播报期、无硬件 AEC 播报期或单轮待按压期自动闭麦（仍允许显式打断或按住抢麦）；</li>
 *   <li>{@link #MUTED}：用户主动静音、会话暂停或系统丢失音频焦点。</li>
 * </ul>
 */
public enum AudioGateState {
    OPEN,
    HOLDING,
    GATED,
    MUTED
}
