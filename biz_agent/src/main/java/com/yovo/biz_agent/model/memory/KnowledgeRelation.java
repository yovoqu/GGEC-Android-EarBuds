package com.yovo.biz_agent.model.memory;

import androidx.annotation.NonNull;

import java.util.Objects;

/** 轻量知识图谱有向关系边（Document Vault [[wikilinks]] 与 SQLite KG 统一模型）。 */
public record KnowledgeRelation(
        @NonNull String sourceEntity,
        @NonNull String relationType,
        @NonNull String targetEntity,
        double confidence,
        long updatedAtMs) {

    public KnowledgeRelation {
        Objects.requireNonNull(sourceEntity, "sourceEntity");
        Objects.requireNonNull(relationType, "relationType");
        Objects.requireNonNull(targetEntity, "targetEntity");
        confidence = Math.max(0.0, Math.min(1.0, confidence));
    }
}
