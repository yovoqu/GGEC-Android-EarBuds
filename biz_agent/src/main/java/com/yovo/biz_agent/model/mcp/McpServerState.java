package com.yovo.biz_agent.model.mcp;

/**
 * 单 MCP Server 连接与能力同步全生命周期状态（13 态有限状态机）。
 */
public enum McpServerState {
    /** 已登记配置，尚未建立连接。 */
    REGISTERED,
    /** 正在获取或静默刷新 OAuth 2.1 / 令牌凭据。 */
    AUTHENTICATING,
    /** 需要交互式 OAuth 登录（如 PKCE 浏览器授权回调）。 */
    AWAITING_USER_AUTH,
    /** 正在建立底层传输链路（Streamable HTTP / HTTP SSE / In-Process）。 */
    CONNECTING,
    /** 传输层已连通，正在执行 JSON-RPC {@code initialize} 协议与能力协商。 */
    INITIALIZING,
    /** 握手完成，正在并行拉取 tools / resources / resourceTemplates / prompts 并完成桥接。 */
    SYNCING_CAPABILITIES,
    /** 完全就绪，工具与资源已桥接注册且心跳健康。 */
    READY,
    /** 探活心跳异常或远端瞬态 5xx 降级：保留只读元信息，暂停工具/资源/提示词派发，等待恢复或重连。 */
    DEGRADED,
    /** 服务端正常关闭空闲 GET SSE 流（EOF）后，携 {@code Last-Event-ID} 静默软重连事件流（不拆除会话或注销工具）。 */
    SSE_SOFT_RECONNECTING,
    /** 会话过期、SSE 连续软重连失败或探测连续失败，正在指数退避 + 抖动等待完整重连。 */
    RECONNECT_BACKOFF,
    /** 正在优雅关闭（注销桥接能力、取消在途 RPC、发送 HTTP DELETE 释放会话）。 */
    SHUTTING_DOWN,
    /** 已安全断开连接。 */
    DISCONNECTED,
    /** 鉴权失败（需人工重新授权或更新凭据）。 */
    AUTH_FAILED,
    /** 不可恢复错误（如协议版本不兼容或 400 握手拒绝）。 */
    FAILED_PERMANENT;

    public boolean isOperational() {
        return this == READY || this == SSE_SOFT_RECONNECTING;
    }

    public boolean isActiveSession() {
        return this == INITIALIZING
                || this == SYNCING_CAPABILITIES
                || this == READY
                || this == DEGRADED
                || this == SSE_SOFT_RECONNECTING;
    }

    public boolean isOffline() {
        return this == REGISTERED
                || this == DISCONNECTED
                || this == AUTH_FAILED
                || this == FAILED_PERMANENT;
    }
}
