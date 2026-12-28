package com.yovo.biz_agent.model.mcp;

/**
 * 经由 MCP {@code initialize} 握手协商得到的服务端能力集合。
 */
public record McpServerCapabilities(
        boolean toolsSupported,
        boolean toolsListChanged,
        boolean resourcesSupported,
        boolean resourcesSubscribe,
        boolean resourcesListChanged,
        boolean promptsSupported,
        boolean promptsListChanged,
        boolean loggingSupported,
        boolean tasksSupported) {

    public static final McpServerCapabilities EMPTY = new McpServerCapabilities(
            false, false, false, false, false, false, false, false, false);
}
