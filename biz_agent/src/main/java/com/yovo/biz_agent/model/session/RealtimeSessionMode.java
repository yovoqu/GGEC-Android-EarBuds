package com.yovo.biz_agent.model.session;

/**
 * 统一实时多模态会话模式（在同一长连接上原地无断连切换，严格设备与插件无关）：
 * <ul>
 *   <li>{@link #INTERACTIVE_CALL}：主动多轮语音对话，高响应、必答、禁用静默决策工具。</li>
 *   <li>{@link #SINGLE_TURN_QA}：显式单轮短问答（空闲触发），强制 {@code MANUAL_COMMIT}，答完排空后自动结束。</li>
 *   <li>{@link #AMBIENT_COMPANION}：主动陪伴 / 静默观察（持续多模态感知流），默认 {@code SILENT_LISTENING}，启用本地门控与克制主动触达。</li>
 * </ul>
 */
public enum RealtimeSessionMode {
    INTERACTIVE_CALL,
    SINGLE_TURN_QA,
    AMBIENT_COMPANION
}
