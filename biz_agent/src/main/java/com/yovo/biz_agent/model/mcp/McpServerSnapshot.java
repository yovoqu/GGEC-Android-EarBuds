package com.yovo.biz_agent.model.mcp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * 单个 MCP Server 的不可变运行时观测快照。
 */
public record McpServerSnapshot(
        @NonNull String serverId,
        @NonNull McpServerState state,
        @Nullable String negotiatedProtocolVersion,
        @Nullable String mcpSessionId,
        int toolCount,
        int resourceCount,
        int resourceTemplateCount,
        int promptCount,
        @Nullable String lastError,
        long updatedAtMs) {

    public McpServerSnapshot {
        Objects.requireNonNull(serverId, "serverId");
        Objects.requireNonNull(state, "state");
        toolCount = Math.max(0, toolCount);
        resourceCount = Math.max(0, resourceCount);
        resourceTemplateCount = Math.max(0, resourceTemplateCount);
        promptCount = Math.max(0, promptCount);
    }
}
