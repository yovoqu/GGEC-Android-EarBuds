package com.yovo.biz_agent.model.session;

/**
 * 统一运行时活动态（零具体 Agent 或 UI 耦合，由 UI 层结合 mode 与 visualStreamActive 投影）：
 * <ul>
 *   <li>{@link #IDLE}：未建立会话 / 空闲</li>
 *   <li>{@link #STANDBY}：离线低功耗待命唤醒态（无云端连接，保留本地 Pre-roll）</li>
 *   <li>{@link #WAKING}：端侧/语义唤醒确认中</li>
 *   <li>{@link #CONNECTING}：建连或弱网重连中</li>
 *   <li>{@link #CONNECTED_READY}：云端已接通热备待命（如半双工已接通，等待按住或物理 VAD 发送即时消息）</li>
 *   <li>{@link #SILENT_LISTENING}：静默聆听 / 环境观察中（主动陪伴默认态，结合 visualStreamActive 呈现视觉感知）</li>
 *   <li>{@link #LISTENING}：正在聆听（自由说、UI 按住即时消息、物理 VAD 即时消息统一归口）</li>
 *   <li>{@link #THINKING}：理解与思考生成中</li>
 *   <li>{@link #SPEAKING}：语音播报中</li>
 *   <li>{@link #MUTED}：麦克风已静音</li>
 *   <li>{@link #SUSPENDED}：断网或音频焦点丢失导致挂起/重连中</li>
 *   <li>{@link #ENDED}：会话正常结束（区别于异常错误）</li>
 *   <li>{@link #ERROR}：异常错误态</li>
 * </ul>
 */
public enum AgentActivityState {
    IDLE,
    STANDBY,
    WAKING,
    CONNECTING,
    CONNECTED_READY,
    SILENT_LISTENING,
    LISTENING,
    THINKING,
    SPEAKING,
    MUTED,
    SUSPENDED,
    ENDED,
    ERROR
}
