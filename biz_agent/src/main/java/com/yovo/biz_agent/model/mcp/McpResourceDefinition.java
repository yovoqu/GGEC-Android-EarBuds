package com.yovo.biz_agent.model.mcp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * 远端 MCP Server 暴露的精确 URI 只读资源定义。
 */
public record McpResourceDefinition(
        @NonNull String uri,
        @NonNull String name,
        @NonNull String description,
        @NonNull String mimeType,
        @Nullable Long sizeBytes) {

    public McpResourceDefinition {
        Objects.requireNonNull(uri, "uri");
        if (uri.isBlank()) {
            throw new IllegalArgumentException("resource uri must not be blank");
        }
        name = name == null ? uri : name;
        description = description == null ? "" : description;
        mimeType = (mimeType == null || mimeType.isBlank()) ? "application/octet-stream" : mimeType;
    }
}
