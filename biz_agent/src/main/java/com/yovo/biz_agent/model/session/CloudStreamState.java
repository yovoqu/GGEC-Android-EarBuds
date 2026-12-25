package com.yovo.biz_agent.model.session;

/**
 * 云端 AI 流通道生命周期状态（与 {@link AgentDialogState} 彻底正交）：
 * 只表达 App ↔ 云端 AI 实时通道的启停与连接健康状态。
 */
public enum CloudStreamState {
    /** 未建立或已正常停止云端 AI 流。 */
    STOPPED,
    /** 正在与云端 AI 建立实时通道与协议握手。 */
    CONNECTING,
    /** 云端 AI 流已启动并完成握手就绪。 */
    CONNECTED,
    /** 断网或传输波动导致通道挂起/正在自动重连。 */
    RECONNECTING,
    /** 正在排空尾音并优雅停止云端 AI 流。 */
    STOPPING,
    /** 通道发生不可自愈错误（鉴权/模型/超时/重试耗尽）。 */
    ERROR
}
