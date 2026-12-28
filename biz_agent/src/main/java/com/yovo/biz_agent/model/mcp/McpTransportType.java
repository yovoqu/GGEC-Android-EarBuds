package com.yovo.biz_agent.model.mcp;

/**
 * MCP 协议传输层类型。
 */
public enum McpTransportType {
    /** MCP 2025-03-26+ 一等标准：单一 HTTPS 端点支持 JSON 短回包与 SSE 流式下行。 */
    STREAMABLE_HTTP,
    /** MCP 2024-11-05 向后兼容模式：双端点 HTTP POST + SSE。 */
    LEGACY_HTTP_SSE,
    /** 同进程零网络开销传输通道（宿主本地桥接与确定性单测）。 */
    IN_PROCESS
}
