package com.yovo.biz_agent.model.mcp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.session.ContentPart;

import java.util.List;
import java.util.Objects;

/**
 * MCP 2025-11-25 服务端反向模型补全请求（{@code sampling/createMessage}，支持 tools 与 toolChoice）。
 */
public record McpSamplingRequest(
        @NonNull String serverId,
        @NonNull List<SamplingMessage> messages,
        @Nullable String systemPrompt,
        @NonNull List<McpToolDefinition> tools,
        @Nullable String toolChoice,
        int maxTokens,
        @Nullable Double temperature,
        @NonNull List<String> stopSequences) {

    public McpSamplingRequest {
        Objects.requireNonNull(serverId, "serverId");
        messages = List.copyOf(Objects.requireNonNull(messages, "messages"));
        tools = List.copyOf(Objects.requireNonNull(tools, "tools"));
        stopSequences = List.copyOf(Objects.requireNonNull(stopSequences, "stopSequences"));
        if (maxTokens <= 0) {
            throw new IllegalArgumentException("maxTokens must be > 0");
        }
    }

    public record SamplingMessage(
            @NonNull String role,
            @NonNull List<ContentPart> content) {
        public SamplingMessage {
            Objects.requireNonNull(role, "role");
            if (role.isBlank()) {
                throw new IllegalArgumentException("role must not be blank");
            }
            content = List.copyOf(Objects.requireNonNull(content, "content"));
        }
    }
}
