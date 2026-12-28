package com.yovo.biz_agent.model.mcp;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.session.ContentPart;

import java.util.List;
import java.util.Objects;

/**
 * MCP {@code prompts/get} 返回的单条结构化提示词消息。
 */
public record McpPromptMessage(
        @NonNull String role,
        @NonNull List<ContentPart> content) {

    public McpPromptMessage {
        Objects.requireNonNull(role, "role");
        if (role.isBlank()) {
            throw new IllegalArgumentException("role must not be blank");
        }
        content = List.copyOf(Objects.requireNonNull(content, "content"));
    }
}
