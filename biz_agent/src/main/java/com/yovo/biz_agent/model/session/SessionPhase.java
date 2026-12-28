package com.yovo.biz_agent.model.session;

/**
 * 逻辑会话生命周期（内核层 1 · 3 态）：
 * <ul>
 *   <li>{@link #STANDBY}：未激活或已结束；离线唤醒路由仅在此态生效；</li>
 *   <li>{@link #RUNNING}：活跃陪伴/对话进行中（结合 {@link RealtimeSessionMode} 决定行为策略）；</li>
 *   <li>{@link #PAUSED}：用户主动暂停陪伴（零音视频上行、停播、抑制主动发言，但保留上下文与续传句柄以支持无损恢复）。</li>
 * </ul>
 */
public enum SessionPhase {
    STANDBY,
    RUNNING,
    PAUSED
}
