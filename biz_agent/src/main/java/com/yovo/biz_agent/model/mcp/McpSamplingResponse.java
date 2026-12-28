package com.yovo.biz_agent.model.mcp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.session.ContentPart;

import java.util.List;
import java.util.Objects;

/**
 * MCP {@code sampling/createMessage} 响应结果。
 */
public record McpSamplingResponse(
        @NonNull String role,
        @NonNull List<ContentPart> content,
        @NonNull String model,
        @Nullable String stopReason) {

    public McpSamplingResponse {
        Objects.requireNonNull(role, "role");
        content = List.copyOf(Objects.requireNonNull(content, "content"));
        Objects.requireNonNull(model, "model");
    }
}
