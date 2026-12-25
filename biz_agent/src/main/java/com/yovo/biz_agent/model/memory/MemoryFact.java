package com.yovo.biz_agent.model.memory;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;
import java.util.Objects;

/** Tier 3 语义事实记忆（支持来源溯源、冲突替代、向量侧车与标签）。 */
public record MemoryFact(
        @NonNull String id,
        @NonNull MemoryScope scope,
        @NonNull MemoryCategory category,
        @NonNull String title,
        @NonNull String content,
        @NonNull List<String> tags,
        @NonNull List<String> links,
        double confidence,
        double importance,
        int accessCount,
        long lastAccessedAtMs,
        @Nullable String sourceEpisodeId,
        @Nullable String supersededById,
        @Nullable float[] embedding,
        @NonNull MemoryStatus status,
        long createdAtMs,
        long updatedAtMs) {

    public MemoryFact {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(content, "content");
        tags = List.copyOf(Objects.requireNonNull(tags, "tags"));
        links = List.copyOf(Objects.requireNonNull(links, "links"));
        confidence = Math.max(0.0, Math.min(1.0, confidence));
        importance = Math.max(0.0, Math.min(1.0, importance));
        accessCount = Math.max(0, accessCount);
        embedding = embedding == null ? null : embedding.clone();
        Objects.requireNonNull(status, "status");
    }

    @Nullable
    public float[] embeddingCopy() {
        return embedding == null ? null : embedding.clone();
    }
}
