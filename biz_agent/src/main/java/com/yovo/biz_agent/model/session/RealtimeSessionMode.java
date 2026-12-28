package com.yovo.biz_agent.model.session;

/**
 * 统一实时多模态会话模式（在同一长连接上原地无断连切换，严格设备与插件无关）：
 * <ul>
 *   <li>{@link #TOUCH_TO_TALK}：触摸/按键触发态（持续连接但默认闭合上行闸门，仅在用户显式触摸/按住期间采音并回复，零环境误触发）。</li>
 *   <li>{@link #AMBIENT_COMPANION}：主动陪伴 / 静默观察（持续后台静默感知，严禁非核心语音进入上下文与 UI，仅通过核心语义门控仲裁才主动回复）。</li>
 *   <li>{@link #INTERACTIVE_CALL}：实时自由对话（多轮连续语音交流，高响应、必答、禁用静默决策）。</li>
 *   <li>{@link #SINGLE_TURN_QA}：显式单轮短问答（空闲物理按键触发），强制 {@code MANUAL_COMMIT}，答完排空后自动结束。</li>
 * </ul>
 */
public enum RealtimeSessionMode {
    TOUCH_TO_TALK,
    INTERACTIVE_CALL,
    SINGLE_TURN_QA,
    AMBIENT_COMPANION
}
