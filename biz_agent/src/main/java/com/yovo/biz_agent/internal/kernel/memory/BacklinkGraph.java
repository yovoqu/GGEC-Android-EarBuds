package com.yovo.biz_agent.internal.kernel.memory;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.memory.KnowledgeRelation;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 双向链接知识图谱（[[wikilinks]] + 显式关系边）：
 * 同时维护出链与反向入链（Backlinks），支持 1 跳邻域检索。
 */
public final class BacklinkGraph {

    private static final Pattern WIKILINK_PATTERN = Pattern.compile("\\[\\[([^\\]|#]+)(?:\\|[^\\]]+)?]]");

    private final Map<String, Set<String>> outgoing = new HashMap<>();
    private final Map<String, Set<String>> incoming = new HashMap<>();
    private final Map<String, KnowledgeRelation> relations = new HashMap<>();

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
        Set<String> previous = outgoing.remove(normSrc);
        if (previous != null) {
            for (String t : previous) {
                Set<String> in = incoming.get(t);
                if (in != null) {
                    in.remove(normSrc);
                    if (in.isEmpty()) {
                        incoming.remove(t);
                    }
                }
            }
        }
        Set<String> next = new LinkedHashSet<>();
        for (String target : targets) {
            String normTarget = normalize(target);
            if (!normTarget.isEmpty() && !normTarget.equals(normSrc)) {
                next.add(normTarget);
                incoming.computeIfAbsent(normTarget, k -> new LinkedHashSet<>()).add(normSrc);
            }
        }
        if (!next.isEmpty()) {
            outgoing.put(normSrc, next);
        }
    }

    /** 删除文档节点时同时清理其全部出链与反向入链。 */
    public synchronized void removeDocumentLinks(@NonNull String sourceKey) {
        String normSrc = normalize(sourceKey);
        if (normSrc.isEmpty()) {
            return;
        }
        Set<String> outTargets = outgoing.remove(normSrc);
        if (outTargets != null) {
            for (String target : outTargets) {
                Set<String> in = incoming.get(target);
                if (in != null) {
                    in.remove(normSrc);
                    if (in.isEmpty()) {
                        incoming.remove(target);
                    }
                }
            }
        }
        Set<String> inSources = incoming.remove(normSrc);
        if (inSources != null) {
            for (String src : inSources) {
                Set<String> out = outgoing.get(src);
                if (out != null) {
                    out.remove(normSrc);
                    if (out.isEmpty()) {
                        outgoing.remove(src);
                    }
                }
            }
        }
    }

    public synchronized void upsertRelation(@NonNull KnowledgeRelation relation) {
        String key = normalize(relation.sourceEntity()) + "|"
                + normalize(relation.relationType()) + "|"
                + normalize(relation.targetEntity());
        relations.put(key, relation);
        String src = normalize(relation.sourceEntity());
        String dst = normalize(relation.targetEntity());
        outgoing.computeIfAbsent(src, k -> new LinkedHashSet<>()).add(dst);
        incoming.computeIfAbsent(dst, k -> new LinkedHashSet<>()).add(src);
    }

    /** 使指定三元组关系失效，并在无剩余同向关系时同步清理邻接索引。 */
    public synchronized boolean invalidateRelation(
            @NonNull String subject,
            @NonNull String predicate,
            @NonNull String objectValue,
            long invalidatedAtMs) {
        String src = normalize(subject);
        String rel = normalize(predicate);
        String dst = normalize(objectValue);
        String key = src + "|" + rel + "|" + dst;
        KnowledgeRelation removed = relations.remove(key);
        if (removed == null) {
            return false;
        }
        boolean hasOtherSamePair = false;
        for (KnowledgeRelation remaining : relations.values()) {
            if (normalize(remaining.sourceEntity()).equals(src)
                    && normalize(remaining.targetEntity()).equals(dst)) {
                hasOtherSamePair = true;
                break;
            }
        }
        if (!hasOtherSamePair) {
            Set<String> out = outgoing.get(src);
            if (out != null) {
                out.remove(dst);
                if (out.isEmpty()) {
                    outgoing.remove(src);
                }
            }
            Set<String> in = incoming.get(dst);
            if (in != null) {
                in.remove(src);
                if (in.isEmpty()) {
                    incoming.remove(dst);
                }
            }
        }
        return true;
    }

    @NonNull
    public synchronized Set<String> oneHopNeighbors(@NonNull String entityOrDoc) {
        String norm = normalize(entityOrDoc);
        Set<String> neighbors = new LinkedHashSet<>();
        Set<String> out = outgoing.get(norm);
        if (out != null) {
            neighbors.addAll(out);
        }
        Set<String> in = incoming.get(norm);
        if (in != null) {
            neighbors.addAll(in);
        }
        return Set.copyOf(neighbors);
    }

    @NonNull
    public synchronized List<KnowledgeRelation> relationsFor(@NonNull String entity) {
        String norm = normalize(entity);
        List<KnowledgeRelation> out = new ArrayList<>();
        for (KnowledgeRelation r : relations.values()) {
            if (normalize(r.sourceEntity()).equals(norm) || normalize(r.targetEntity()).equals(norm)) {
                out.add(r);
            }
        }
        return List.copyOf(out);
    }

    @NonNull
    public synchronized List<KnowledgeRelation> allRelations() {
        return List.copyOf(relations.values());
    }

    public synchronized void clear() {
        outgoing.clear();
        incoming.clear();
        relations.clear();
    }

    /** 按主题/实体关键词级联移除相关知识图谱边与双链引用（支持 Right-to-be-Forgotten）。 */
    public synchronized int removeMatchingTopic(@NonNull String normalizedTopic) {
        if (normalizedTopic.isBlank()) {
            return 0;
        }
        int removed = 0;
        Iterator<Map.Entry<String, KnowledgeRelation>> it = relations.entrySet().iterator();
        while (it.hasNext()) {
            KnowledgeRelation r = it.next().getValue();
            if (normalize(r.sourceEntity()).contains(normalizedTopic)
                    || normalize(r.targetEntity()).contains(normalizedTopic)
                    || normalize(r.relationType()).contains(normalizedTopic)) {
                it.remove();
                removed++;
            }
        }
        outgoing.entrySet().removeIf(e -> {
            if (e.getKey().contains(normalizedTopic)) {
                return true;
            }
            e.getValue().removeIf(target -> target.contains(normalizedTopic));
            return e.getValue().isEmpty();
        });
        incoming.entrySet().removeIf(e -> {
            if (e.getKey().contains(normalizedTopic)) {
                return true;
            }
            e.getValue().removeIf(src -> src.contains(normalizedTopic));
            return e.getValue().isEmpty();
        });
        return removed;
    }

    @NonNull
    public static String normalize(@NonNull String raw) {
        return raw.trim().toLowerCase(Locale.ROOT);
    }
}
