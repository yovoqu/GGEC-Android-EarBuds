package com.yovo.biz_agent.model.memory;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;
import java.util.Set;

/** 混合记忆检索查询。 */
public record MemoryQuery(
        @NonNull String queryText,
        @Nullable float[] queryEmbedding,
        @NonNull Set<MemoryScope> scopes,
        int topK,
        boolean includeGraphNeighbors) {

    public MemoryQuery {
        Objects.requireNonNull(queryText, "queryText");
        queryEmbedding = queryEmbedding == null ? null : queryEmbedding.clone();
        scopes = Set.copyOf(Objects.requireNonNull(scopes, "scopes"));
        topK = Math.max(1, topK);
    }

    @Nullable
    public float[] queryEmbeddingCopy() {
        return queryEmbedding == null ? null : queryEmbedding.clone();
    }
}
