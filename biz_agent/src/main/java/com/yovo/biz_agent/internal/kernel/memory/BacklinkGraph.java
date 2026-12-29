package com.yovo.biz_agent.internal.kernel.memory;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.memory.KnowledgeRelation;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 双向链接知识图谱（[[wikilinks]] + 双时态显式关系边）：
 * 同时维护出链、反向入链（Backlinks）以及失效边历史时间戳，支持当前态与 {@code asOfTimestampMs} 历史 1 跳邻域检索。
 */
public final class BacklinkGraph {

    /** 携带可选失效时间戳的知识图谱关系记录（供 Vault 持久化与双时态时间点查询使用）。 */
    public record RelationEntry(
            @NonNull KnowledgeRelation relation,
            @Nullable Long invalidatedAtMs) {
        public RelationEntry {
            Objects.requireNonNull(relation, "relation");
        }

        public boolean isActive() {
            return invalidatedAtMs == null;
        }

        public boolean isValidAt(long asOfTimestampMs) {
            if (relation.updatedAtMs() > asOfTimestampMs) {
                return false;
            }
            return invalidatedAtMs == null || invalidatedAtMs > asOfTimestampMs;
        }
    }

    private static final Pattern WIKILINK_PATTERN = Pattern.compile("\\[\\[([^\\]|#]+)(?:\\|[^\\]]+)?]]");

    private final Map<String, Set<String>> docOutgoing = new HashMap<>();
    private final Map<String, Set<String>> docIncoming = new HashMap<>();
    private final Map<String, Set<String>> relOutgoing = new HashMap<>();
    private final Map<String, Set<String>> relIncoming = new HashMap<>();
    private final Map<String, RelationEntry> relations = new HashMap<>();

    @NonNull
    public static List<String> extractWikiLinks(@NonNull String markdown) {
        Set<String> found = new LinkedHashSet<>();
        Matcher matcher = WIKILINK_PATTERN.matcher(markdown);
        while (matcher.find()) {
            String target = matcher.group(1).trim();
            if (!target.isEmpty()) {
                found.add(target);
            }
        }
        return List.copyOf(found);
    }

    public synchronized void updateDocumentLinks(@NonNull String sourceKey, @NonNull List<String> targets) {
        String normSrc = normalize(sourceKey);
        Set<String> previous = docOutgoing.remove(normSrc);
        if (previous != null) {
            for (String t : previous) {
                Set<String> in = docIncoming.get(t);
                if (in != null) {
                    in.remove(normSrc);
                    if (in.isEmpty()) {
                        docIncoming.remove(t);
                    }
                }
            }
        }
        Set<String> next = new LinkedHashSet<>();
        for (String target : targets) {
            String normTarget = normalize(target);
            if (!normTarget.isEmpty() && !normTarget.equals(normSrc)) {
                next.add(normTarget);
                docIncoming.computeIfAbsent(normTarget, k -> new LinkedHashSet<>()).add(normSrc);
            }
        }
        if (!next.isEmpty()) {
            docOutgoing.put(normSrc, next);
        }
    }

    /** 删除文档节点时同时清理其全部文档出链与反向入链。 */
    public synchronized void removeDocumentLinks(@NonNull String sourceKey) {
        String normSrc = normalize(sourceKey);
        if (normSrc.isEmpty()) {
            return;
        }
        Set<String> outTargets = docOutgoing.remove(normSrc);
        if (outTargets != null) {
            for (String target : outTargets) {
                Set<String> in = docIncoming.get(target);
                if (in != null) {
                    in.remove(normSrc);
                    if (in.isEmpty()) {
                        docIncoming.remove(target);
                    }
                }
            }
        }
        Set<String> inSources = docIncoming.remove(normSrc);
        if (inSources != null) {
            for (String src : inSources) {
                Set<String> out = docOutgoing.get(src);
                if (out != null) {
                    out.remove(normSrc);
                    if (out.isEmpty()) {
                        docOutgoing.remove(src);
                    }
                }
            }
        }
    }

    public synchronized void upsertRelation(@NonNull KnowledgeRelation relation) {
        upsertRelationEntry(relation, null);
    }

    /** 恢复或写入带可选失效时间戳的关系边（非破坏性保留双时态历史）。 */
    public synchronized void upsertRelationEntry(
            @NonNull KnowledgeRelation relation,
            @Nullable Long invalidatedAtMs) {
        String src = normalize(relation.sourceEntity());
        String rel = normalize(relation.relationType());
        String dst = normalize(relation.targetEntity());
        String key = src + "|" + rel + "|" + dst;
        relations.put(key, new RelationEntry(relation, invalidatedAtMs));
        if (invalidatedAtMs == null) {
            relOutgoing.computeIfAbsent(src, k -> new LinkedHashSet<>()).add(dst);
            relIncoming.computeIfAbsent(dst, k -> new LinkedHashSet<>()).add(src);
        } else {
            pruneActiveRelationEdgeIfUnused(src, dst);
        }
    }

    /** 非破坏性使指定三元组关系失效：保留历史失效时间戳，并从当前活跃邻接索引移除。 */
    public synchronized boolean invalidateRelation(
            @NonNull String subject,
            @NonNull String predicate,
            @NonNull String objectValue,
            long invalidatedAtMs) {
        String src = normalize(subject);
        String rel = normalize(predicate);
        String dst = normalize(objectValue);
        String key = src + "|" + rel + "|" + dst;
        RelationEntry existing = relations.get(key);
        if (existing == null || !existing.isActive()) {
            return false;
        }
        relations.put(key, new RelationEntry(existing.relation(), invalidatedAtMs));
        pruneActiveRelationEdgeIfUnused(src, dst);
        return true;
    }

    @NonNull
    public synchronized Set<String> oneHopNeighbors(@NonNull String entityOrDoc) {
        return oneHopNeighbors(entityOrDoc, null);
    }

    /** 返回 1 跳邻居集合；当 {@code asOfTimestampMs != null} 时按双时态区间过滤关系边。 */
    @NonNull
    public synchronized Set<String> oneHopNeighbors(
            @NonNull String entityOrDoc,
            @Nullable Long asOfTimestampMs) {
        String norm = normalize(entityOrDoc);
        if (norm.isEmpty()) {
            return Set.of();
        }
        Set<String> neighbors = new LinkedHashSet<>();
        Set<String> dOut = docOutgoing.get(norm);
        if (dOut != null) {
            neighbors.addAll(dOut);
        }
        Set<String> dIn = docIncoming.get(norm);
        if (dIn != null) {
            neighbors.addAll(dIn);
        }
        if (asOfTimestampMs == null) {
            Set<String> rOut = relOutgoing.get(norm);
            if (rOut != null) {
                neighbors.addAll(rOut);
            }
            Set<String> rIn = relIncoming.get(norm);
            if (rIn != null) {
                neighbors.addAll(rIn);
            }
        } else {
            for (RelationEntry entry : relations.values()) {
                if (!entry.isValidAt(asOfTimestampMs)) {
                    continue;
                }
                String src = normalize(entry.relation().sourceEntity());
                String dst = normalize(entry.relation().targetEntity());
                if (src.equals(norm)) {
                    neighbors.add(dst);
                } else if (dst.equals(norm)) {
                    neighbors.add(src);
                }
            }
        }
        return Set.copyOf(neighbors);
    }

    @NonNull
    public synchronized List<KnowledgeRelation> relationsFor(@NonNull String entity) {
        return relationsFor(entity, null);
    }

    /** 返回实体在当前或指定历史时间点有效的关系边列表。 */
    @NonNull
    public synchronized List<KnowledgeRelation> relationsFor(
            @NonNull String entity,
            @Nullable Long asOfTimestampMs) {
        String norm = normalize(entity);
        List<KnowledgeRelation> out = new ArrayList<>();
        for (RelationEntry entry : relations.values()) {
            boolean matchesTime = asOfTimestampMs == null
                    ? entry.isActive()
                    : entry.isValidAt(asOfTimestampMs);
            if (!matchesTime) {
                continue;
            }
            KnowledgeRelation r = entry.relation();
            if (normalize(r.sourceEntity()).equals(norm) || normalize(r.targetEntity()).equals(norm)) {
                out.add(r);
            }
        }
        return List.copyOf(out);
    }

    @NonNull
    public synchronized List<KnowledgeRelation> allRelations() {
        List<KnowledgeRelation> out = new ArrayList<>();
        for (RelationEntry entry : relations.values()) {
            if (entry.isActive()) {
                out.add(entry.relation());
            }
        }
        return List.copyOf(out);
    }

    /** 返回包含历史失效边在内的全部关系记录（供 Vault 持久化保存）。 */
    @NonNull
    public synchronized List<RelationEntry> allRelationEntries() {
        return List.copyOf(relations.values());
    }

    public synchronized void clear() {
        docOutgoing.clear();
        docIncoming.clear();
        relOutgoing.clear();
        relIncoming.clear();
        relations.clear();
    }

    /** 仅清空文档 [[wikilinks]] 邻接层，保留显式知识图谱关系边。 */
    public synchronized void clearDocumentLinks() {
        docOutgoing.clear();
        docIncoming.clear();
    }

    /** 按主题/实体关键词级联移除相关知识图谱边（含历史失效边）与双链引用（支持 Right-to-be-Forgotten）。 */
    public synchronized int removeMatchingTopic(@NonNull String normalizedTopic) {
        if (normalizedTopic.isBlank()) {
            return 0;
        }
        int removed = 0;
        Iterator<Map.Entry<String, RelationEntry>> it = relations.entrySet().iterator();
        while (it.hasNext()) {
            KnowledgeRelation r = it.next().getValue().relation();
            if (normalize(r.sourceEntity()).contains(normalizedTopic)
                    || normalize(r.targetEntity()).contains(normalizedTopic)
                    || normalize(r.relationType()).contains(normalizedTopic)) {
                it.remove();
                removed++;
            }
        }
        pruneMapByTopic(docOutgoing, normalizedTopic);
        pruneMapByTopic(docIncoming, normalizedTopic);
        pruneMapByTopic(relOutgoing, normalizedTopic);
        pruneMapByTopic(relIncoming, normalizedTopic);
        return removed;
    }

    private void pruneActiveRelationEdgeIfUnused(@NonNull String src, @NonNull String dst) {
        for (RelationEntry entry : relations.values()) {
            if (!entry.isActive()) {
                continue;
            }
            if (normalize(entry.relation().sourceEntity()).equals(src)
                    && normalize(entry.relation().targetEntity()).equals(dst)) {
                return;
            }
        }
        Set<String> out = relOutgoing.get(src);
        if (out != null) {
            out.remove(dst);
            if (out.isEmpty()) {
                relOutgoing.remove(src);
            }
        }
        Set<String> in = relIncoming.get(dst);
        if (in != null) {
            in.remove(src);
            if (in.isEmpty()) {
                relIncoming.remove(dst);
            }
        }
    }

    private static void pruneMapByTopic(@NonNull Map<String, Set<String>> map, @NonNull String normalizedTopic) {
        map.entrySet().removeIf(e -> {
            if (e.getKey().contains(normalizedTopic)) {
                return true;
            }
            e.getValue().removeIf(target -> target.contains(normalizedTopic));
            return e.getValue().isEmpty();
        });
    }

    @NonNull
    public static String normalize(@NonNull String raw) {
        return raw.trim().toLowerCase(Locale.ROOT);
    }
}
