package com.yovo.biz_agent.model.memory;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * Tier 3 语义与程序性事实记忆（支持双时态区间、实体三元组、生命周期状态、向量模型隔离与证据溯源）。
 */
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
        long updatedAtMs,
        @NonNull String subject,
        @NonNull String predicate,
        @NonNull String objectValue,
        int evidenceCount,
        @NonNull BiTemporalSpan temporal,
        @NonNull FactLifecycleState lifecycleState,
        @Nullable String embeddingModelId,
        int embeddingDimensions,
        @NonNull List<String> sourceEpisodeIds) {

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
        subject = subject == null ? "" : subject.trim();
        predicate = predicate == null ? "" : predicate.trim();
        objectValue = objectValue == null ? "" : objectValue.trim();
        evidenceCount = Math.max(1, evidenceCount);
        temporal = temporal == null ? defaultTemporal(status, createdAtMs, updatedAtMs) : temporal;
        lifecycleState = lifecycleState == null ? FactLifecycleState.fromMemoryStatus(status) : lifecycleState;
        if (embeddingModelId != null && embeddingModelId.isBlank()) {
            embeddingModelId = null;
        }
        embeddingDimensions = embedding != null ? embedding.length : Math.max(0, embeddingDimensions);
        sourceEpisodeIds = mergeEpisodeIds(sourceEpisodeId, sourceEpisodeIds);
        if (sourceEpisodeId == null && !sourceEpisodeIds.isEmpty()) {
            sourceEpisodeId = sourceEpisodeIds.get(0);
        }
    }

    /** 向后兼容的 17 参数经典构造器（保留既有调用点 100% 源码与二进制兼容）。 */
    public MemoryFact(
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
        this(
                id,
                scope,
                category,
                title,
                content,
                tags,
                links,
                confidence,
                importance,
                accessCount,
                lastAccessedAtMs,
                sourceEpisodeId,
                supersededById,
                embedding,
                status,
                createdAtMs,
                updatedAtMs,
                "",
                "",
                "",
                1,
                defaultTemporal(status, createdAtMs, updatedAtMs),
                FactLifecycleState.fromMemoryStatus(status),
                null,
                embedding != null ? embedding.length : 0,
                sourceEpisodeId != null && !sourceEpisodeId.isBlank() ? List.of(sourceEpisodeId) : List.of());
    }

    @Nullable
    public float[] embeddingCopy() {
        return embedding == null ? null : embedding.clone();
    }

    public boolean hasTriple() {
        return !subject.isBlank() && !predicate.isBlank();
    }

    public boolean isCurrentlyActive() {
        return lifecycleState == FactLifecycleState.ACTIVE
                && status == MemoryStatus.ACTIVE
                && temporal.validUntilMs() == null;
    }

    public boolean isValidAt(long asOfTimestampMs) {
        if (lifecycleState == FactLifecycleState.FORGOTTEN || lifecycleState == FactLifecycleState.CANDIDATE) {
            return false;
        }
        if (status == MemoryStatus.DELETED) {
            return false;
        }
        return temporal.isValidAt(asOfTimestampMs);
    }

    /** 校验该事实携带的向量是否严格归属于目标 Embedding 模型与维度，杜绝跨模型混算余弦相似度。 */
    public boolean matchesEmbeddingSpace(@Nullable String targetModelId, int targetDimensions) {
        if (embedding == null || embedding.length == 0 || targetDimensions <= 0) {
            return false;
        }
        if (embedding.length != targetDimensions) {
            return false;
        }
        if (embeddingDimensions > 0 && embeddingDimensions != targetDimensions) {
            return false;
        }
        boolean targetHasModel = targetModelId != null && !targetModelId.isBlank();
        boolean factHasModel = embeddingModelId != null && !embeddingModelId.isBlank();
        if (targetHasModel) {
            return targetModelId.equals(embeddingModelId);
        }
        return !factHasModel;
    }

    @NonNull
    public MemoryFact withEmbedding(
            @Nullable float[] newEmbedding,
            @Nullable String newModelId,
            int newDimensions,
            long nowMs) {
        int dims = newEmbedding != null ? newEmbedding.length : Math.max(0, newDimensions);
        return new MemoryFact(
                id, scope, category, title, content, tags, links,
                confidence, importance, accessCount, lastAccessedAtMs,
                sourceEpisodeId, supersededById, newEmbedding, status,
                createdAtMs, nowMs,
                subject, predicate, objectValue, evidenceCount,
                temporal, lifecycleState, newModelId, dims, sourceEpisodeIds);
    }

    @NonNull
    public MemoryFact withSuperseded(@NonNull String newFactId, long newValidFromMs, long nowMs) {
        BiTemporalSpan nextSpan = temporal.supersede(newValidFromMs, nowMs);
        return new MemoryFact(
                id, scope, category, title, content, tags, links,
                confidence, importance, accessCount, lastAccessedAtMs,
                sourceEpisodeId, newFactId, embedding, MemoryStatus.SUPERSEDED,
                createdAtMs, nowMs,
                subject, predicate, objectValue, evidenceCount,
                nextSpan, FactLifecycleState.SUPERSEDED,
                embeddingModelId, embeddingDimensions, sourceEpisodeIds);
    }

    @NonNull
    public MemoryFact withLifecycle(
            @NonNull FactLifecycleState nextState,
            @NonNull BiTemporalSpan nextTemporal,
            long nowMs) {
        return new MemoryFact(
                id, scope, category, title, content, tags, links,
                confidence, importance, accessCount, lastAccessedAtMs,
                sourceEpisodeId, supersededById, embedding, nextState.toMemoryStatus(),
                createdAtMs, nowMs,
                subject, predicate, objectValue, evidenceCount,
                nextTemporal, nextState,
                embeddingModelId, embeddingDimensions, sourceEpisodeIds);
    }

    @NonNull
    public MemoryFact withAccess(long accessedAtMs) {
        return new MemoryFact(
                id, scope, category, title, content, tags, links,
                confidence, importance, accessCount + 1, accessedAtMs,
                sourceEpisodeId, supersededById, embedding, status,
                createdAtMs, updatedAtMs,
                subject, predicate, objectValue, evidenceCount,
                temporal, lifecycleState,
                embeddingModelId, embeddingDimensions, sourceEpisodeIds);
    }

    @NonNull
    private static BiTemporalSpan defaultTemporal(
            @NonNull MemoryStatus status,
            long createdAtMs,
            long updatedAtMs) {
        if (status == MemoryStatus.ACTIVE) {
            return BiTemporalSpan.activeFrom(createdAtMs, createdAtMs);
        }
        long end = Math.max(createdAtMs, updatedAtMs);
        return new BiTemporalSpan(createdAtMs, end, createdAtMs, end);
    }

    @NonNull
    private static List<String> mergeEpisodeIds(
            @Nullable String primaryEpisodeId,
            @Nullable List<String> episodeIds) {
        Set<String> merged = new LinkedHashSet<>();
        if (primaryEpisodeId != null && !primaryEpisodeId.isBlank()) {
            merged.add(primaryEpisodeId.trim());
        }
        if (episodeIds != null) {
            for (String epId : episodeIds) {
                if (epId != null && !epId.isBlank()) {
                    merged.add(epId.trim());
                }
            }
        }
        return merged.isEmpty() ? List.of() : List.copyOf(new ArrayList<>(merged));
    }
}
