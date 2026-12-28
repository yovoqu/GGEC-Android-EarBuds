package com.yovo.biz_agent.internal.kernel.mcp;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.internal.port.ToolRegistry;
import com.yovo.biz_agent.spi.ToolExecutor;

import java.util.List;
import java.util.Objects;

/**
 * MCP Adapter 向 Tool Engine 推送与原子摘除工具的窄出口（Provider Sink）。
 * <p>所有 MCP 工具经由此端口注入统一 Tool Engine，绝不在 MCP 模块内自建第二套工具注册表或调度器。</p>
 */
public interface McpToolSink {

    void replaceTools(@NonNull String ownerId, @NonNull List<ToolExecutor> tools);

    void clearTools(@NonNull String ownerId);

    @NonNull
    static McpToolSink forRegistry(@NonNull ToolRegistry toolRegistry) {
        Objects.requireNonNull(toolRegistry, "toolRegistry");
        return new McpToolSink() {
            @Override
            public void replaceTools(@NonNull String ownerId, @NonNull List<ToolExecutor> tools) {
                toolRegistry.replaceOwnerTools(ownerId, tools);
            }

            @Override
            public void clearTools(@NonNull String ownerId) {
                toolRegistry.unregisterOwner(ownerId);
            }
        };
    }
}
