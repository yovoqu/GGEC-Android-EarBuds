package com.yovo.biz_agent.internal.kernel.memory;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 纯 Java Okapi BM25 倒排索引引擎（k1=1.5, b=0.75）：
 * 支持增量索引、删除、文档长度归一化打分与毫秒级词法召回。
 */
public final class Bm25InvertedIndex {

    private static final double K1 = 1.5;
    private static final double B = 0.75;

    public record ScoredDoc(@NonNull String docId, double score) {
    }

    private final Map<String, Map<String, Integer>> postings = new HashMap<>();
    private final Map<String, Integer> docLengths = new HashMap<>();
    private final Map<String, Set<String>> docTerms = new HashMap<>();
    private long totalTokenCount;

    public synchronized void index(@NonNull String docId, @NonNull String text) {
        remove(docId);
        List<String> tokens = HybridTokenizer.tokenize(text);
        if (tokens.isEmpty()) {
            return;
        }
        Map<String, Integer> tfMap = new HashMap<>();
        for (String t : tokens) {
            tfMap.merge(t, 1, Integer::sum);
        }
        docLengths.put(docId, tokens.size());
        docTerms.put(docId, new HashSet<>(tfMap.keySet()));
        totalTokenCount += tokens.size();
        for (Map.Entry<String, Integer> entry : tfMap.entrySet()) {
            postings.computeIfAbsent(entry.getKey(), k -> new HashMap<>())
                    .put(docId, entry.getValue());
        }
    }

    public synchronized void remove(@NonNull String docId) {
        Integer previousLen = docLengths.remove(docId);
        if (previousLen != null) {
            totalTokenCount = Math.max(0L, totalTokenCount - previousLen);
        }
        Set<String> terms = docTerms.remove(docId);
        if (terms != null) {
            for (String term : terms) {
                Map<String, Integer> p = postings.get(term);
                if (p != null) {
                    p.remove(docId);
                    if (p.isEmpty()) {
                        postings.remove(term);
                    }
                }
            }
        }
    }

    public synchronized void clear() {
        postings.clear();
        docLengths.clear();
        docTerms.clear();
        totalTokenCount = 0L;
    }

    public synchronized int documentCount() {
        return docLengths.size();
    }

    @NonNull
    public synchronized List<ScoredDoc> search(@NonNull String queryText, int limit) {
        int n = docLengths.size();
        if (n == 0 || limit <= 0) {
            return List.of();
        }
        List<String> queryTerms = HybridTokenizer.tokenize(queryText);
        if (queryTerms.isEmpty()) {
            return List.of();
        }
        double avgDl = (double) totalTokenCount / n;
        Map<String, Double> scores = new HashMap<>();
        Set<String> uniqueTerms = new HashSet<>(queryTerms);
        for (String term : uniqueTerms) {
            Map<String, Integer> docs = postings.get(term);
            if (docs == null || docs.isEmpty()) {
                continue;
            }
            int df = docs.size();
            double idf = Math.log(1.0 + (n - df + 0.5) / (df + 0.5));
            for (Map.Entry<String, Integer> e : docs.entrySet()) {
                String docId = e.getKey();
                int tf = e.getValue();
                int dl = docLengths.getOrDefault(docId, 1);
                double denom = tf + K1 * (1.0 - B + B * (dl / Math.max(1.0, avgDl)));
                double termScore = idf * ((tf * (K1 + 1.0)) / denom);
                scores.merge(docId, termScore, Double::sum);
            }
        }
        List<ScoredDoc> ranked = new ArrayList<>(scores.size());
        for (Map.Entry<String, Double> e : scores.entrySet()) {
            if (e.getValue() > 0.0) {
                ranked.add(new ScoredDoc(e.getKey(), e.getValue()));
            }
        }
        ranked.sort(Comparator.comparingDouble(ScoredDoc::score).reversed());
        return ranked.size() > limit ? List.copyOf(ranked.subList(0, limit)) : List.copyOf(ranked);
    }
}
