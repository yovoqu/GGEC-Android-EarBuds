package com.yovo.biz_agent.model.session;

/**
 * 统一实时多模态会话模式（彻底消除多 Agent 双轨争抢通道，由单一灵眸 Agent 在同一长连接上原地切换）：
 * <ul>
 *   <li>{@link #INTERACTIVE_CALL}：主动多轮语音通话（全屏对话 / 手机 / 耳机），高响应、必答、禁用 {@code stay_silent}。</li>
 *   <li>{@link #SINGLE_TURN_QA}：显式单轮短问答（外设空闲态按键触发），强制 {@code MANUAL_COMMIT}，答完排空后自动结束进入 {@code ENDED}。</li>
 *   <li>{@link #AMBIENT_COMPANION}：主动陪伴 / 静默聆听（持续音视频感知流），默认 {@code SILENT_LISTENING}，启用本地门控 + {@code semantic_vad} + {@code stay_silent} + {@code ProactivityEngine}。</li>
 * </ul>
 */
public enum RealtimeSessionMode {
    INTERACTIVE_CALL,
    SINGLE_TURN_QA,
    AMBIENT_COMPANION
}
