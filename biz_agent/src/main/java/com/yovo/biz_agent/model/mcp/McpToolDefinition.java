package com.yovo.biz_agent.model.mcp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolSpec;

import java.util.Objects;

/**
 * 远端 MCP Server 声明的原始工具定义（未经命名空间映射与风险提权）。
 */
public record McpToolDefinition(
        @NonNull String name,
        @NonNull String description,
        @NonNull String inputSchemaJson,
        @NonNull ToolAnnotations annotations,
        @Nullable String title) {

    public McpToolDefinition {
        Objects.requireNonNull(name, "name");
        if (name.isBlank()) {
            throw new IllegalArgumentException("MCP tool name must not be blank");
        }
        description = description == null ? "" : description;
        inputSchemaJson = (inputSchemaJson == null || inputSchemaJson.isBlank())
                ? ToolSpec.EMPTY_OBJECT_SCHEMA
                : inputSchemaJson;
        annotations = annotations == null ? ToolAnnotations.ACTION_OPEN_WORLD : annotations;
    }

    public McpToolDefinition(
            @NonNull String name,
            @NonNull String description,
            @NonNull String inputSchemaJson,
            @NonNull ToolAnnotations annotations) {
        this(name, description, inputSchemaJson, annotations, null);
    }
}
