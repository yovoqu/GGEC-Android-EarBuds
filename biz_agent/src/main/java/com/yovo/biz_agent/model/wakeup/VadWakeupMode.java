package com.yovo.biz_agent.model.wakeup;

/**
 * VAD 唤醒路由模式（可单一启用，也可与主动陪伴/显式即时消息正交组合）：
 * <ul>
 *   <li>{@link #OFF}：关闭 VAD 触发（仅依赖显式按压/指令或主动陪伴）。</li>
 *   <li>{@link #PHYSICAL_ONLY}：单一物理 VAD 模式 —— 设备物理 VAD 信号直接提升为高优即时消息（跳过模型 VAD）。</li>
 *   <li>{@link #MODEL_ONLY}：单一模型 VAD 模式 —— 由模型/语义 VAD 识别用户开口并产生即时消息。</li>
 *   <li>{@link #HYBRID_CASCADE}：物理 VAD + 模型 VAD 正交级联 —— L1 物理 VAD 开闸 + Pre-roll，L2 WakeupDetector 二次确认。</li>
 * </ul>
 */
public enum VadWakeupMode {
    OFF,
    PHYSICAL_ONLY,
    MODEL_ONLY,
    HYBRID_CASCADE
}
