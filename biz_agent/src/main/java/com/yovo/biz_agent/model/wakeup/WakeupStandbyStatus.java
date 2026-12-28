package com.yovo.biz_agent.model.wakeup;

/**
 * 离线待命唤醒指示（仅在逻辑会话处于 {@code STANDBY} 时生效，绝不追踪或镜像活跃会话内的对话态）：
 * <ul>
 *   <li>{@link #DORMANT}：未布防（全局关闭或无支持混合唤醒的终端）；</li>
 *   <li>{@link #ARMED}：离线低功耗布防待命中；</li>
 *   <li>{@link #VERIFYING}：L1 物理/端侧 VAD 触发，L2 {@code WakeupDetector} 正在二次确认。</li>
 * </ul>
 */
public enum WakeupStandbyStatus {
    DORMANT,
    ARMED,
    VERIFYING
}
