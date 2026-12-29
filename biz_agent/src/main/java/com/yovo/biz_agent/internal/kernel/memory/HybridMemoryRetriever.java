package com.yovo.biz_agent.internal.kernel.memory;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.MemoryStore;
import com.yovo.biz_agent.model.memory.MemoryFact;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryQuery;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 双记忆引擎共用三路混合检索器：
 * 词法 BM25 + 语义向量 + 知识图谱 1 跳 -> RRF (k=60) 融合 -> 双时态过滤 -> 艾宾浩斯时间衰减 -> 重要性与置信度加权。
 */
public final class HybridMemoryRetriever {

    private static final double RRF_K = 60.0;
    private static final double WEIGHT_LEXICAL = 1.0;
    private static final double WEIGHT_VECTOR = 1.2;
    private static final double WEIGHT_GRAPH = 0.7;
    private static final double DECAY_LAMBDA_PER_DAY = 0.03;
    private static final double MILLIS_PER_DAY = 86_400_000.0;

    private static final class Acc {
        final MemoryFact fact;
        double rrfScore;
        final StringBuilder sources = new StringBuilder();

        Acc(MemoryFact fact) {
            this.fact = fact;
        }

        void add(double delta, String source) {
            rrfScore += delta;
            if (sources.length() > 0) {
                sources.append('+');
            }
            sources.append(source);
        }
    }

    private final AgentClock clock;

    public HybridMemoryRetriever(@NonNull AgentClock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    @NonNull
    public List<MemoryHit> search(@NonNull MemoryStore store, @NonNull MemoryQuery query) {
        int candidateLimit = Math.max(15, query.topK() * 3);
        List<MemoryHit> lexical = store.searchLexical(query, candidateLimit);
        List<MemoryHit> vector = store.searchVector(query, candidateLimit);
        List<MemoryHit> graph = store.searchGraph(query, Math.max(10, query.topK() * 2));

        Long asOf = query.asOfTimestampMs();
        Map<String, Acc> fused = new LinkedHashMap<>();
        accumulate(fused, lexical, WEIGHT_LEXICAL, "bm25", asOf);
        accumulate(fused, vector, WEIGHT_VECTOR, "vec", asOf);
        accumulate(fused, graph, WEIGHT_GRAPH, "kg", asOf);

        long now = clock.nowMs();
        long refTime = asOf != null ? asOf : now;
        List<MemoryHit> ranked = new ArrayList<>(fused.size());
        for (Acc acc : fused.values()) {
            long effectiveAccessMs = effectiveAccessTimeMs(acc.fact, asOf);
            double ageDays = Math.max(0.0, (refTime - effectiveAccessMs) / MILLIS_PER_DAY);
            double recency = 0.65 + 0.35 * Math.exp(-DECAY_LAMBDA_PER_DAY * ageDays);
            double importanceBoost = 0.5 + 0.5 * acc.fact.importance();
            double confidenceFactor = 0.7 + 0.3 * acc.fact.confidence();
            double finalScore = acc.rrfScore * recency * importanceBoost * confidenceFactor;
            ranked.add(new MemoryHit(acc.fact, finalScore, acc.sources.toString()));
        }
        ranked.sort(Comparator.comparingDouble(MemoryHit::score).reversed());
        int limit = Math.min(query.topK(), ranked.size());
        List<MemoryHit> top = List.copyOf(ranked.subList(0, limit));
        if (asOf == null) {
            for (MemoryHit hit : top) {
                store.recordFactAccess(hit.fact().id(), now);
            }
        }
        return top;
    }

    private static void accumulate(
            Map<String, Acc> fused,
            List<MemoryHit> hits,
            double weight,
            String sourceLabel,
            @Nullable Long asOfTimestampMs) {
        int rank = 0;
        for (MemoryHit hit : hits) {
            MemoryFact fact = hit.fact();
            if (!matchesTemporal(fact, asOfTimestampMs)) {
                continue;
            }
            rank++;
            double contribution = weight / (RRF_K + rank);
            fused.computeIfAbsent(fact.id(), k -> new Acc(fact))
                    .add(contribution, sourceLabel);
        }
    }

    private static long effectiveAccessTimeMs(@NonNull MemoryFact fact, @Nullable Long asOfTimestampMs) {
        if (asOfTimestampMs == null) {
            return fact.lastAccessedAtMs();
        }
        long lastAccessed = fact.lastAccessedAtMs();
        if (lastAccessed <= asOfTimestampMs) {
            return lastAccessed;
        }
        return Math.min(fact.createdAtMs(), asOfTimestampMs);
    }

    private static boolean matchesTemporal(@NonNull MemoryFact fact, @Nullable Long asOfTimestampMs) {
        return asOfTimestampMs == null ? fact.isCurrentlyActive() : fact.isValidAt(asOfTimestampMs);
    }
}
