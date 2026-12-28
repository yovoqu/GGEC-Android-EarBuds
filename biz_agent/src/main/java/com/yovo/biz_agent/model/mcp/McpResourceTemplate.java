package com.yovo.biz_agent.model.mcp;

import androidx.annotation.NonNull;

import java.util.Objects;

/**
 * 远端 MCP Server 暴露的 RFC 6570 URI 模板资源定义（如 {@code calendar://events/{date}}）。
 */
public record McpResourceTemplate(
        @NonNull String uriTemplate,
        @NonNull String name,
        @NonNull String description,
        @NonNull String mimeType) {

    public McpResourceTemplate {
        Objects.requireNonNull(uriTemplate, "uriTemplate");
        if (uriTemplate.isBlank()) {
            throw new IllegalArgumentException("uriTemplate must not be blank");
        }
        name = name == null ? uriTemplate : name;
        description = description == null ? "" : description;
        mimeType = (mimeType == null || mimeType.isBlank()) ? "application/octet-stream" : mimeType;
    }
}
