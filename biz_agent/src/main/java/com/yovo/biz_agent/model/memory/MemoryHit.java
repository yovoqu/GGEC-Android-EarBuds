package com.yovo.biz_agent.model.memory;

import androidx.annotation.NonNull;

import java.util.Objects;

/** 混合记忆检索命中结果（含融合分与召回来源）。 */
public record MemoryHit(
        @NonNull MemoryFact fact,
        double score,
        @NonNull String matchSource) {

    public MemoryHit {
        Objects.requireNonNull(fact, "fact");
        Objects.requireNonNull(matchSource, "matchSource");
    }
}
