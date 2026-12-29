package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * 外部 MCP 服务连接状态快照（纯领域模型）。
 */
public record AgentMcpServerInfo(
        @NonNull String serverId,
        @NonNull String displayName,
        @NonNull String state,
        int toolCount,
        int resourceCount,
        @Nullable String lastError) {

    public AgentMcpServerInfo {
        Objects.requireNonNull(serverId, "serverId");
        Objects.requireNonNull(displayName, "displayName");
        Objects.requireNonNull(state, "state");
    }
}
