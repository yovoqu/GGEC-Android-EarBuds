package com.yovo.biz_agent.model.session;

/**
 * 物理云端通道生命周期（内核层 2 · 4 态，与逻辑会话 {@link SessionPhase} 严格解耦）：
 * <ul>
 *   <li>{@link #DISCONNECTED}：物理通道未连接（未启动、长暂停自动休眠或已终止）；</li>
 *   <li>{@link #CONNECTING}：首次建连或模型/GoAway 换轨握手中；</li>
 *   <li>{@link #CONNECTED}：物理双向流通道已就绪；</li>
 *   <li>{@link #RECONNECTING}：断网挂起或指数退避重连恢复中。</li>
 * </ul>
 */
public enum TransportState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    RECONNECTING
}
