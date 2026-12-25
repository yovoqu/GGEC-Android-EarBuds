package com.yovo.biz_agent.model.tool;

import androidx.annotation.NonNull;

import java.util.Objects;

/** MCP 风格外部只读数据源描述（按 URI 彻底解耦具体数据源）。 */
public record ResourceDescriptor(
        @NonNull String uri,
        @NonNull String name,
        @NonNull String description,
        @NonNull String mimeType) {

    public ResourceDescriptor {
        Objects.requireNonNull(uri, "uri");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(mimeType, "mimeType");
    }
}
