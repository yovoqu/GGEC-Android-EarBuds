package com.yovo.biz_agent.model.memory;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;
import java.util.Set;

/**
 * 混合记忆检索查询（支持双时态时间点回溯 {@code asOfTimestampMs} 与向量模型空间隔离）。
 */
public record MemoryQuery(
        @NonNull String queryText,
        @Nullable float[] queryEmbedding,
        @NonNull Set<MemoryScope> scopes,
        int topK,
        boolean includeGraphNeighbors,
        @Nullable Long asOfTimestampMs,
        @Nullable String embeddingModelId) {

    public MemoryQuery {
        Objects.requireNonNull(queryText, "queryText");
        queryEmbedding = queryEmbedding == null ? null : queryEmbedding.clone();
        scopes = Set.copyOf(Objects.requireNonNull(scopes, "scopes"));
        topK = Math.max(1, topK);
        if (embeddingModelId != null && embeddingModelId.isBlank()) {
            embeddingModelId = null;
        }
    }

    /** 向后兼容的 5 参数构造器（默认仅检索当前有效事实 {@code asOfTimestampMs == null}）。 */
    public MemoryQuery(
            @NonNull String queryText,
            @Nullable float[] queryEmbedding,
            @NonNull Set<MemoryScope> scopes,
            int topK,
            boolean includeGraphNeighbors) {
        this(queryText, queryEmbedding, scopes, topK, includeGraphNeighbors, null, null);
    }

    /** 支持双时态时间点回溯的 6 参数构造器。 */
    public MemoryQuery(
            @NonNull String queryText,
            @Nullable float[] queryEmbedding,
            @NonNull Set<MemoryScope> scopes,
            int topK,
            boolean includeGraphNeighbors,
            @Nullable Long asOfTimestampMs) {
        this(queryText, queryEmbedding, scopes, topK, includeGraphNeighbors, asOfTimestampMs, null);
    }

    @Nullable
    public float[] queryEmbeddingCopy() {
        return queryEmbedding == null ? null : queryEmbedding.clone();
    }

    public boolean isHistoricalQuery() {
        return asOfTimestampMs != null;
    }

    @NonNull
    public MemoryQuery withQueryEmbedding(@Nullable float[] embedding, @Nullable String modelId) {
        return new MemoryQuery(
                queryText,
                embedding,
                scopes,
                topK,
                includeGraphNeighbors,
                asOfTimestampMs,
                modelId);
    }

    @NonNull
    public MemoryQuery withAsOfTimestampMs(@Nullable Long targetAsOfTimestampMs) {
        return new MemoryQuery(
                queryText,
                queryEmbedding,
                scopes,
                topK,
                includeGraphNeighbors,
                targetAsOfTimestampMs,
                embeddingModelId);
    }
}
