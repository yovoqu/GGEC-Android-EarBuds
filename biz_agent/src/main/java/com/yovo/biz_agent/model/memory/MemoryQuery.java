package com.yovo.biz_agent.model.memory;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;
import java.util.Set;

/**
 * 混合记忆检索查询（支持双时态时间点回溯 {@code asOfTimestampMs}、向量模型空间隔离与实时查询向量化策略控制）。
 */
public record MemoryQuery(
        @NonNull String queryText,
        @Nullable float[] queryEmbedding,
        @NonNull Set<MemoryScope> scopes,
        int topK,
        boolean includeGraphNeighbors,
        @Nullable Long asOfTimestampMs,
        @Nullable String embeddingModelId,
        boolean allowLiveEmbedding,
        @Nullable Long liveEmbeddingTimeoutMs) {

    public MemoryQuery {
        Objects.requireNonNull(queryText, "queryText");
        queryEmbedding = queryEmbedding == null ? null : queryEmbedding.clone();
        scopes = Set.copyOf(Objects.requireNonNull(scopes, "scopes"));
        topK = Math.max(1, topK);
        if (embeddingModelId != null && embeddingModelId.isBlank()) {
            embeddingModelId = null;
        }
        if (liveEmbeddingTimeoutMs != null && liveEmbeddingTimeoutMs <= 0L) {
            liveEmbeddingTimeoutMs = null;
        }
    }

    /** 5 参数构造器（默认仅检索当前有效事实 {@code asOfTimestampMs == null} 且允许实时向量化）。 */
    public MemoryQuery(
            @NonNull String queryText,
            @Nullable float[] queryEmbedding,
            @NonNull Set<MemoryScope> scopes,
            int topK,
            boolean includeGraphNeighbors) {
        this(queryText, queryEmbedding, scopes, topK, includeGraphNeighbors, null, null, true, null);
    }

    /** 支持双时态时间点回溯的 6 参数构造器。 */
    public MemoryQuery(
            @NonNull String queryText,
            @Nullable float[] queryEmbedding,
            @NonNull Set<MemoryScope> scopes,
            int topK,
            boolean includeGraphNeighbors,
            @Nullable Long asOfTimestampMs) {
        this(queryText, queryEmbedding, scopes, topK, includeGraphNeighbors, asOfTimestampMs, null, true, null);
    }

    /** 支持双时态时间点回溯与向量模型空间隔离的 7 参数构造器。 */
    public MemoryQuery(
            @NonNull String queryText,
            @Nullable float[] queryEmbedding,
            @NonNull Set<MemoryScope> scopes,
            int topK,
            boolean includeGraphNeighbors,
            @Nullable Long asOfTimestampMs,
            @Nullable String embeddingModelId) {
        this(queryText, queryEmbedding, scopes, topK, includeGraphNeighbors,
                asOfTimestampMs, embeddingModelId, true, null);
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
                modelId,
                allowLiveEmbedding,
                liveEmbeddingTimeoutMs);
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
                embeddingModelId,
                allowLiveEmbedding,
                liveEmbeddingTimeoutMs);
    }

    @NonNull
    public MemoryQuery withLiveEmbeddingPolicy(boolean allowLive, @Nullable Long timeoutMs) {
        return new MemoryQuery(
                queryText,
                queryEmbedding,
                scopes,
                topK,
                includeGraphNeighbors,
                asOfTimestampMs,
                embeddingModelId,
                allowLive,
                timeoutMs);
    }
}
