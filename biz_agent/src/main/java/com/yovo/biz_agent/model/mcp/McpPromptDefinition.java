package com.yovo.biz_agent.model.mcp;

import androidx.annotation.NonNull;

import java.util.List;
import java.util.Objects;

/**
 * 远端 MCP Server 提供的结构化 Prompt 模板定义（{@code prompts/list}）。
 */
public record McpPromptDefinition(
        @NonNull String name,
        @NonNull String description,
        @NonNull List<PromptArgument> arguments) {

    public McpPromptDefinition {
        Objects.requireNonNull(name, "name");
        if (name.isBlank()) {
            throw new IllegalArgumentException("prompt name must not be blank");
        }
        description = description == null ? "" : description;
        arguments = List.copyOf(Objects.requireNonNull(arguments, "arguments"));
    }

    public record PromptArgument(
            @NonNull String name,
            @NonNull String description,
            boolean required) {
        public PromptArgument {
            Objects.requireNonNull(name, "name");
            if (name.isBlank()) {
                throw new IllegalArgumentException("argument name must not be blank");
            }
            description = description == null ? "" : description;
        }
    }
}
