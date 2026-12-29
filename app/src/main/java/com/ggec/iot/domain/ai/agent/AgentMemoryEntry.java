package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;

import java.util.Objects;

/**
 * 记忆条目领域视图（纯 Java，隔离 {@code :biz_agent} 内部存储结构）。
 */
public record AgentMemoryEntry(
        @NonNull String id,
        @NonNull String content,
        double score,
        long updatedAtMs) {

    public AgentMemoryEntry {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(content, "content");
    }
}
