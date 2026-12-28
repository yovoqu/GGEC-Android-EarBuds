package com.yovo.biz_agent.internal.kernel.memory;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.kernel.storage.AtomicFileCodec;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.MemoryStore;
import com.yovo.biz_agent.model.agent.Modality;
import com.yovo.biz_agent.model.memory.BiTemporalSpan;
import com.yovo.biz_agent.model.memory.CoreMemoryBlock;
import com.yovo.biz_agent.model.memory.FactLifecycleState;
import com.yovo.biz_agent.model.memory.KnowledgeRelation;
import com.yovo.biz_agent.model.memory.MemoryBackendMode;
import com.yovo.biz_agent.model.memory.MemoryCategory;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.memory.MemoryFact;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryQuery;
import com.yovo.biz_agent.model.memory.MemoryScope;
import com.yovo.biz_agent.model.memory.MemoryStatus;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 模式 A：完整本地文档记忆引擎（Local-First Vault 架构）：
 * <ul>
 *   <li>Markdown + YAML Frontmatter 为唯一人类可读真源（RULES.md / MEMORY.md / core/ / topics/ / daily/）</li>
 *   <li>.index/ 派生加速层：崩溃安全 WAL + 中英文 Okapi BM25 倒排（活跃/历史双索引）+ [[wikilinks]] 双向图谱 + 模型隔离向量侧车 + SHA-256 指纹自愈重建</li>
 *   <li>双时态非破坏性演进：支持 {@code asOfTimestampMs} 历史时间点回溯与按主题级联遗忘</li>
 * </ul>
 */
public final class DocumentVaultMemoryEngine implements MemoryStore, BiTemporalFactStore {

    private static final String TAG = "DocumentVaultMemory";
    private static final int MEMORY_INDEX_MAX_LINES = 200;
    private static final int MEMORY_INDEX_MAX_BYTES = 24 * 1024;
    private static final DateTimeFormatter DAY_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);

    private record StoredVector(@Nullable String modelId, int dimensions, @NonNull float[] vector) {
    }

    private final File vaultDir;
    private final File rulesFile;
    private final File memoryIndexFile;
    private final File coreDir;
    private final File topicsDir;
    private final File dailyDir;
    private final File indexDir;
    private final File manifestFile;
    private final File relationsFile;
    private final File vectorsFile;
    private final File episodesStateFile;
    private final VaultWal wal;
    private final AgentClock clock;
    private final AgentLogger logger;

    private final Bm25InvertedIndex activeBm25 = new Bm25InvertedIndex();
    private final Bm25InvertedIndex historicalBm25 = new Bm25InvertedIndex();
    private final BacklinkGraph graph = new BacklinkGraph();
    private final Map<String, MemoryFact> factsById = new LinkedHashMap<>();
    private final Map<String, String> docHashes = new HashMap<>();
    private final Set<String> consolidatedEpisodeIds = new HashSet<>();
    private boolean initialized;

    public DocumentVaultMemoryEngine(
            @NonNull File rootDir,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger) {
        this.vaultDir = new File(Objects.requireNonNull(rootDir, "rootDir"), "memory_vault");
        this.rulesFile = new File(vaultDir, "RULES.md");
        this.memoryIndexFile = new File(vaultDir, "MEMORY.md");
        this.coreDir = new File(vaultDir, "core");
        this.topicsDir = new File(vaultDir, "topics");
        this.dailyDir = new File(vaultDir, "daily");
        this.indexDir = new File(vaultDir, ".index");
        this.manifestFile = new File(indexDir, "manifest.json");
        this.relationsFile = new File(indexDir, "backlink_graph.json");
        this.vectorsFile = new File(indexDir, "vectors.json");
        this.episodesStateFile = new File(indexDir, "episodes_consolidated.json");
        this.wal = new VaultWal(indexDir, logger);
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    @NonNull
    public File vaultDir() {
        return vaultDir;
    }

    @NonNull
    @Override
    public MemoryBackendMode backendMode() {
        return MemoryBackendMode.DOCUMENT_VAULT;
    }

    private synchronized void ensureInitialized() {
        if (initialized) {
            return;
        }
        initialized = true;
        replayWalIfNeeded();
        loadConsolidatedMarkers();
        loadVectorsAndRelations();
        rebuildOrSyncFromMarkdownTruth();
    }

    /** 显式从 Markdown 真源增量同步或自愈重建全部 .index/ 派生索引（支持外部手工编辑 .md）。 */
    public synchronized void rebuildOrSyncFromMarkdownTruth() {
        initialized = true;
        activeBm25.clear();
        historicalBm25.clear();
        factsById.clear();
        docHashes.clear();
        Map<String, StoredVector> savedVectors = loadVectorMap();

        File[] files = topicsDir.listFiles((dir, name) -> name.endsWith(".md"));
        if (files != null) {
            for (File f : files) {
                try {
                    String raw = AtomicFileCodec.readUtf8OrNull(f);
                    if (raw == null || raw.isBlank()) {
                        continue;
                    }
                    docHashes.put(f.getName(), sha256Hex(raw));
                    MemoryFact fact = decodeFactMarkdown(f.getName(), raw, savedVectors);
                    factsById.put(fact.id(), fact);
                    indexFactInMemory(fact);
                } catch (IOException ex) {
                    logger.e(TAG, "Failed to load topic file: " + f.getName(), ex);
                }
            }
        }
        saveManifest();
    }

    @NonNull
    @Override
    public synchronized String loadRules() {
        ensureInitialized();
        try {
            String raw = AtomicFileCodec.readUtf8OrNull(rulesFile);
            if (raw == null || raw.isBlank()) {
                return "";
            }
            return MarkdownFrontmatterCodec.decode(raw).body();
        } catch (IOException ex) {
            logger.e(TAG, "Failed to read RULES.md", ex);
            return "";
        }
    }

    @Override
    public synchronized void saveRules(@NonNull String rulesMarkdown) {
        ensureInitialized();
        Map<String, String> fm = new LinkedHashMap<>();
        fm.put("type", "procedural_rules");
        fm.put("updated_at", String.valueOf(clock.nowMs()));
        String content = MarkdownFrontmatterCodec.encode(fm, rulesMarkdown);
        try {
            AtomicFileCodec.writeUtf8Atomic(rulesFile, content);
        } catch (IOException ex) {
            logger.e(TAG, "Failed to write RULES.md", ex);
        }
    }

    @NonNull
    @Override
    public synchronized List<CoreMemoryBlock> listCoreBlocks() {
        ensureInitialized();
        File[] files = coreDir.listFiles((dir, name) -> name.endsWith(".md"));
        if (files == null || files.length == 0) {
            return List.of();
        }
        List<CoreMemoryBlock> out = new ArrayList<>();
        for (File f : files) {
            CoreMemoryBlock block = readCoreBlockFile(f);
            if (block != null) {
                out.add(block);
            }
        }
        out.sort(Comparator.comparing(CoreMemoryBlock::key));
        return List.copyOf(out);
    }

    @Nullable
    @Override
    public synchronized CoreMemoryBlock loadCoreBlock(@NonNull String key) {
        ensureInitialized();
        File f = coreBlockFile(key);
        return f.exists() ? readCoreBlockFile(f) : null;
    }

    @Override
    public synchronized void saveCoreBlock(@NonNull CoreMemoryBlock block) {
        ensureInitialized();
        String tx = wal.begin("SAVE_CORE", block.key(), block.content());
        try {
            Map<String, String> fm = new LinkedHashMap<>();
            fm.put("key", block.key());
            fm.put("max_chars", String.valueOf(block.maxChars()));
            fm.put("updated_at", String.valueOf(block.updatedAtMs()));
            AtomicFileCodec.writeUtf8Atomic(coreBlockFile(block.key()),
                    MarkdownFrontmatterCodec.encode(fm, block.content()));
            wal.commit(tx);
        } catch (IOException ex) {
            logger.e(TAG, "Failed to save core block " + block.key(), ex);
        }
    }

    @Override
    public synchronized void appendEpisode(@NonNull MemoryEpisode episode) {
        ensureInitialized();
        String day = DAY_FMT.format(Instant.ofEpochMilli(episode.createdAtMs()));
        File dayFile = new File(dailyDir, day + ".md");
        try {
            if (!dayFile.exists()) {
                Map<String, String> fm = new LinkedHashMap<>();
                fm.put("date", day);
                fm.put("type", "daily_episodes");
                AtomicFileCodec.writeUtf8Atomic(dayFile,
                        MarkdownFrontmatterCodec.encode(fm, "# Daily Memory Log: " + day));
            }
            JSONObject meta = new JSONObject();
            meta.put("id", episode.id());
            meta.put("sessionId", episode.sessionId());
            meta.put("agentId", episode.agentId());
            meta.put("modality", episode.modality().name());
            meta.put("role", episode.role());
            meta.put("importance", episode.importance());
            meta.put("ts", episode.createdAtMs());
            String entry = "\n- [" + episode.role() + "@" + episode.agentId() + "] "
                    + episode.content().replace("\n", " ")
                    + " <!-- ep:" + meta + " -->";
            AtomicFileCodec.appendLineFsync(dayFile, entry);
        } catch (IOException | JSONException ex) {
            logger.e(TAG, "Failed to append daily episode", ex);
        }
    }

    @NonNull
    @Override
    public synchronized List<MemoryEpisode> listUnconsolidatedEpisodes(int limit) {
        ensureInitialized();
        List<MemoryEpisode> all = listAllEpisodes(Math.max(limit * 2, 200));
        List<MemoryEpisode> out = new ArrayList<>();
        for (MemoryEpisode ep : all) {
            if (!consolidatedEpisodeIds.contains(ep.id()) && !ep.consolidated()) {
                out.add(ep);
                if (out.size() >= limit) {
                    break;
                }
            }
        }
        return List.copyOf(out);
    }

    @Override
    public synchronized void markEpisodesConsolidated(@NonNull List<String> episodeIds) {
        ensureInitialized();
        consolidatedEpisodeIds.addAll(episodeIds);
        saveConsolidatedMarkers();
    }

    @NonNull
    @Override
    public synchronized List<MemoryEpisode> listAllEpisodes(int limit) {
        ensureInitialized();
        File[] files = dailyDir.listFiles((dir, name) -> name.endsWith(".md"));
        if (files == null || files.length == 0) {
            return List.of();
        }
        List<File> sorted = new ArrayList<>(List.of(files));
        sorted.sort(Comparator.comparing(File::getName).reversed());
        List<MemoryEpisode> out = new ArrayList<>();
        for (File f : sorted) {
            try {
                String raw = AtomicFileCodec.readUtf8OrNull(f);
                if (raw == null) {
                    continue;
                }
                for (String line : raw.split("\n")) {
                    int start = line.indexOf("<!-- ep:");
                    int end = line.lastIndexOf("-->");
                    if (start < 0 || end <= start) {
                        continue;
                    }
                    String jsonStr = line.substring(start + 8, end).trim();
                    JSONObject meta = new JSONObject(jsonStr);
                    String id = meta.getString("id");
                    int textStart = line.indexOf("] ");
                    String content = textStart > 0 && textStart + 2 < start
                            ? line.substring(textStart + 2, start).trim() : "";
                    out.add(new MemoryEpisode(
                            id,
                            meta.optString("sessionId", ""),
                            meta.optString("agentId", ""),
                            Modality.valueOf(meta.optString("modality", Modality.TEXT.name())),
                            meta.optString("role", "user"),
                            content,
                            meta.optDouble("importance", 0.5),
                            consolidatedEpisodeIds.contains(id),
                            meta.optLong("ts", 0L)));
                    if (out.size() >= limit) {
                        return List.copyOf(out);
                    }
                }
            } catch (IOException | JSONException | IllegalArgumentException ex) {
                logger.e(TAG, "Failed to parse daily file " + f.getName(), ex);
            }
        }
        return List.copyOf(out);
    }

    @Override
    public synchronized void upsertFact(@NonNull MemoryFact fact) {
        ensureInitialized();
        String tx = wal.begin("UPSERT_FACT", fact.id(), fact.title());
        try {
            File topicFile = topicFile(fact);
            String markdown = encodeFactMarkdown(fact);
            AtomicFileCodec.writeUtf8Atomic(topicFile, markdown);
            docHashes.put(topicFile.getName(), sha256Hex(markdown));
            factsById.put(fact.id(), fact);
            indexFactInMemory(fact);
            saveVectorMap();
            refreshMemoryIndexFile();
            saveManifest();
            wal.commit(tx);
        } catch (IOException ex) {
            logger.e(TAG, "Failed to upsert fact id=" + fact.id(), ex);
        }
    }

    @Nullable
    @Override
    public synchronized MemoryFact loadFact(@NonNull String factId) {
        ensureInitialized();
        return factsById.get(factId);
    }

    @NonNull
    @Override
    public synchronized List<MemoryFact> listActiveFacts(@Nullable MemoryScope scopeFilter) {
        ensureInitialized();
        List<MemoryFact> out = new ArrayList<>();
        for (MemoryFact f : factsById.values()) {
            if (!f.isCurrentlyActive()) {
                continue;
            }
            if (scopeFilter != null && !f.scope().equals(scopeFilter)) {
                continue;
            }
            out.add(f);
        }
        out.sort(Comparator.comparingLong(MemoryFact::updatedAtMs).reversed());
        return List.copyOf(out);
    }

    /** 返回包含历史 SUPERSEDED / EXPIRED 在内的全部未遗忘事实（供双时态冲突消解、迁移与级联遗忘使用）。 */
    @NonNull
    public synchronized List<MemoryFact> listAllFacts(@Nullable MemoryScope scopeFilter) {
        ensureInitialized();
        List<MemoryFact> out = new ArrayList<>();
        for (MemoryFact f : factsById.values()) {
            if (scopeFilter != null && !f.scope().equals(scopeFilter)) {
                continue;
            }
            out.add(f);
        }
        out.sort(Comparator.comparingLong(MemoryFact::updatedAtMs).reversed());
        return List.copyOf(out);
    }

    @Override
    public synchronized void markFactSuperseded(
            @NonNull String oldFactId,
            @NonNull String newFactId,
            long nowMs) {
        ensureInitialized();
        MemoryFact existing = factsById.get(oldFactId);
        if (existing == null) {
            return;
        }
        MemoryFact updated = existing.withSuperseded(newFactId, nowMs, nowMs);
        upsertFact(updated);
    }

    @Override
    public synchronized void deleteFact(@NonNull String factId) {
        ensureInitialized();
        MemoryFact removed = factsById.remove(factId);
        activeBm25.remove(factId);
        historicalBm25.remove(factId);
        if (removed != null) {
            File f = topicFile(removed);
            if (f.exists()) {
                f.delete();
            }
            docHashes.remove(f.getName());
            refreshMemoryIndexFile();
            saveManifest();
            saveVectorMap();
        }
    }

    /** 级联清理与主题匹配的图谱边与反向链接。 */
    public synchronized int removeRelationsMatching(@NonNull String topic) {
        ensureInitialized();
        int removed = graph.removeMatchingTopic(BacklinkGraph.normalize(topic));
        if (removed > 0) {
            saveRelations();
        }
        return removed;
    }

    @Override
    public synchronized void recordFactAccess(@NonNull String factId, long accessedAtMs) {
        ensureInitialized();
        MemoryFact f = factsById.get(factId);
        if (f == null) {
            return;
        }
        factsById.put(factId, f.withAccess(accessedAtMs));
    }

    @Override
    public synchronized void upsertRelation(@NonNull KnowledgeRelation relation) {
        ensureInitialized();
        graph.upsertRelation(relation);
        saveRelations();
    }

    @NonNull
    @Override
    public synchronized List<KnowledgeRelation> findNeighbors(@NonNull String entityName) {
        ensureInitialized();
        return graph.relationsFor(entityName);
    }

    @NonNull
    @Override
    public synchronized List<KnowledgeRelation> listAllRelations() {
        ensureInitialized();
        return graph.allRelations();
    }

    @NonNull
    @Override
    public synchronized List<MemoryHit> searchLexical(@NonNull MemoryQuery query, int limit) {
        ensureInitialized();
        Long asOf = query.asOfTimestampMs();
        Map<String, Double> candidateScores = new LinkedHashMap<>();
        int scanLimit = Math.max(limit * 3, 20);
        for (Bm25InvertedIndex.ScoredDoc h : activeBm25.search(query.queryText(), scanLimit)) {
            candidateScores.merge(h.docId(), h.score(), Math::max);
        }
        if (asOf != null) {
            for (Bm25InvertedIndex.ScoredDoc h : historicalBm25.search(query.queryText(), scanLimit)) {
                candidateScores.merge(h.docId(), h.score(), Math::max);
            }
        }
        List<MemoryHit> out = new ArrayList<>();
        for (Map.Entry<String, Double> entry : candidateScores.entrySet()) {
            MemoryFact fact = factsById.get(entry.getKey());
            if (fact == null || !matchesTemporalFilter(fact, asOf)) {
                continue;
            }
            if (!query.scopes().isEmpty() && !query.scopes().contains(fact.scope())) {
                continue;
            }
            out.add(new MemoryHit(fact, entry.getValue(), "vault_bm25"));
        }
        out.sort(Comparator.comparingDouble(MemoryHit::score).reversed());
        return out.size() > limit ? List.copyOf(out.subList(0, limit)) : List.copyOf(out);
    }

    @NonNull
    @Override
    public synchronized List<MemoryHit> searchVector(@NonNull MemoryQuery query, int limit) {
        ensureInitialized();
        float[] qVec = query.queryEmbeddingCopy();
        if (qVec == null || qVec.length == 0) {
            return List.of();
        }
        Long asOf = query.asOfTimestampMs();
        String queryModelId = query.embeddingModelId();
        List<MemoryHit> scored = new ArrayList<>();
        for (MemoryFact fact : factsById.values()) {
            if (!matchesTemporalFilter(fact, asOf)) {
                continue;
            }
            if (!query.scopes().isEmpty() && !query.scopes().contains(fact.scope())) {
                continue;
            }
            if (!fact.matchesEmbeddingSpace(queryModelId, qVec.length)) {
                continue;
            }
            float[] fVec = fact.embeddingCopy();
            if (fVec == null) {
                continue;
            }
            double sim = cosineSimilarity(qVec, fVec);
            if (sim > 0.05) {
                scored.add(new MemoryHit(fact, sim, "vault_vector"));
            }
        }
        scored.sort(Comparator.comparingDouble(MemoryHit::score).reversed());
        return scored.size() > limit ? List.copyOf(scored.subList(0, limit)) : List.copyOf(scored);
    }

    @NonNull
    @Override
    public synchronized List<MemoryHit> searchGraph(@NonNull MemoryQuery query, int limit) {
        ensureInitialized();
        if (!query.includeGraphNeighbors()) {
            return List.of();
        }
        Long asOf = query.asOfTimestampMs();
        List<MemoryHit> seedHits = searchLexical(query, 3);
        Set<String> seedTitles = new HashSet<>();
        Set<String> seenIds = new HashSet<>();
        for (MemoryHit h : seedHits) {
            seedTitles.add(h.fact().title());
            if (!h.fact().subject().isBlank()) {
                seedTitles.add(h.fact().subject());
            }
            if (!h.fact().objectValue().isBlank()) {
                seedTitles.add(h.fact().objectValue());
            }
            seenIds.add(h.fact().id());
        }
        Set<String> neighborKeys = new HashSet<>();
        for (String title : seedTitles) {
            neighborKeys.addAll(graph.oneHopNeighbors(title));
        }
        for (String tok : HybridTokenizer.tokenize(query.queryText())) {
            neighborKeys.addAll(graph.oneHopNeighbors(tok));
        }
        if (neighborKeys.isEmpty()) {
            return List.of();
        }
        List<MemoryHit> out = new ArrayList<>();
        for (MemoryFact fact : factsById.values()) {
            if (!matchesTemporalFilter(fact, asOf) || seenIds.contains(fact.id())) {
                continue;
            }
            if (!query.scopes().isEmpty() && !query.scopes().contains(fact.scope())) {
                continue;
            }
            String normTitle = BacklinkGraph.normalize(fact.title());
            String normSubject = BacklinkGraph.normalize(fact.subject());
            String normObj = BacklinkGraph.normalize(fact.objectValue());
            if (neighborKeys.contains(normTitle)
                    || (!normSubject.isEmpty() && neighborKeys.contains(normSubject))
                    || (!normObj.isEmpty() && neighborKeys.contains(normObj))) {
                out.add(new MemoryHit(fact, 0.8 * fact.importance(), "vault_backlink_graph"));
                if (out.size() >= limit) {
                    break;
                }
            }
        }
        return List.copyOf(out);
    }

    @Override
    public synchronized void compact(long nowMs) {
        ensureInitialized();
        wal.compact();
        refreshMemoryIndexFile();
        saveManifest();
        saveRelations();
        saveVectorMap();
    }

    @Override
    public synchronized void clearAll() {
        activeBm25.clear();
        historicalBm25.clear();
        graph.clear();
        factsById.clear();
        docHashes.clear();
        consolidatedEpisodeIds.clear();
        deleteRecursively(vaultDir);
        initialized = true;
    }

    private void indexFactInMemory(@NonNull MemoryFact fact) {
        activeBm25.remove(fact.id());
        historicalBm25.remove(fact.id());
        if (fact.lifecycleState() == FactLifecycleState.FORGOTTEN
                || fact.lifecycleState() == FactLifecycleState.CANDIDATE
                || fact.status() == MemoryStatus.DELETED) {
            return;
        }
        String indexText = buildSearchableText(fact);
        if (fact.isCurrentlyActive()) {
            activeBm25.index(fact.id(), indexText);
            List<String> allLinks = new ArrayList<>(fact.links());
            allLinks.addAll(BacklinkGraph.extractWikiLinks(fact.content()));
            graph.updateDocumentLinks(fact.title(), allLinks);
        } else {
            historicalBm25.index(fact.id(), indexText);
        }
    }

    @NonNull
    private static String buildSearchableText(@NonNull MemoryFact fact) {
        StringBuilder sb = new StringBuilder();
        sb.append(fact.title()).append(' ').append(fact.content());
        if (!fact.subject().isBlank()) {
            sb.append(' ').append(fact.subject());
        }
        if (!fact.predicate().isBlank()) {
            sb.append(' ').append(fact.predicate());
        }
        if (!fact.objectValue().isBlank()) {
            sb.append(' ').append(fact.objectValue());
        }
        if (!fact.tags().isEmpty()) {
            sb.append(' ').append(String.join(" ", fact.tags()));
        }
        return sb.toString();
    }

    private static boolean matchesTemporalFilter(@NonNull MemoryFact fact, @Nullable Long asOfTimestampMs) {
        if (asOfTimestampMs == null) {
            return fact.isCurrentlyActive();
        }
        return fact.isValidAt(asOfTimestampMs);
    }

    /** 维护 MEMORY.md 路由总表，严格守卫 <=200 行 / 24KB 防记忆腐化红线。 */
    private void refreshMemoryIndexFile() {
        List<MemoryFact> active = new ArrayList<>(listActiveFacts(null));
        active.sort(Comparator.comparingDouble(MemoryFact::importance).reversed()
                .thenComparing(Comparator.comparingLong(MemoryFact::lastAccessedAtMs).reversed()));
        StringBuilder sb = new StringBuilder();
        sb.append("# Curated Memory Index\n\n");
        int lines = 2;
        for (MemoryFact f : active) {
            String line = "- [[" + f.title() + "]] (" + f.category().name().toLowerCase(Locale.ROOT)
                    + "): " + truncateOneLine(f.content(), 100) + "\n";
            if (lines + 1 > MEMORY_INDEX_MAX_LINES
                    || sb.toString().getBytes(StandardCharsets.UTF_8).length
                    + line.getBytes(StandardCharsets.UTF_8).length > MEMORY_INDEX_MAX_BYTES) {
                break;
            }
            sb.append(line);
            lines++;
        }
        try {
            AtomicFileCodec.writeUtf8Atomic(memoryIndexFile, sb.toString());
        } catch (IOException ex) {
            logger.e(TAG, "Failed to update MEMORY.md", ex);
        }
    }

    private void replayWalIfNeeded() {
        List<VaultWal.PendingEntry> pending = wal.readUncommitted();
        if (!pending.isEmpty()) {
            logger.w(TAG, "Detected " + pending.size() + " uncommitted WAL entries; rebuilding index from Markdown truth");
            wal.compact();
        }
    }

    private File coreBlockFile(@NonNull String key) {
        return new File(coreDir, safeSlug(key) + ".md");
    }

    private File topicFile(@NonNull MemoryFact fact) {
        return new File(topicsDir, safeSlug(fact.id()) + ".md");
    }

    @Nullable
    private CoreMemoryBlock readCoreBlockFile(@NonNull File file) {
        try {
            String raw = AtomicFileCodec.readUtf8OrNull(file);
            if (raw == null) {
                return null;
            }
            MarkdownFrontmatterCodec.Document doc = MarkdownFrontmatterCodec.decode(raw);
            String key = doc.frontmatter().getOrDefault("key", file.getName().replace(".md", ""));
            int maxChars = parseIntOr(doc.frontmatter().get("max_chars"), 1200);
            long updated = parseLongOr(doc.frontmatter().get("updated_at"), file.lastModified());
            return new CoreMemoryBlock(key, doc.body(), maxChars, updated);
        } catch (IOException ex) {
            logger.e(TAG, "Failed to read core block " + file.getName(), ex);
            return null;
        }
    }

    private static String encodeFactMarkdown(@NonNull MemoryFact f) {
        Map<String, String> fm = new LinkedHashMap<>();
        fm.put("id", f.id());
        fm.put("scope", f.scope().wireValue());
        fm.put("category", f.category().name());
        fm.put("title", f.title());
        if (!f.subject().isBlank()) {
            fm.put("subject", f.subject());
        }
        if (!f.predicate().isBlank()) {
            fm.put("predicate", f.predicate());
        }
        if (!f.objectValue().isBlank()) {
            fm.put("object_value", f.objectValue());
        }
        fm.put("tags", MarkdownFrontmatterCodec.encodeList(f.tags()));
        fm.put("links", MarkdownFrontmatterCodec.encodeList(f.links()));
        fm.put("confidence", String.valueOf(f.confidence()));
        fm.put("importance", String.valueOf(f.importance()));
        fm.put("evidence_count", String.valueOf(f.evidenceCount()));
        fm.put("access_count", String.valueOf(f.accessCount()));
        fm.put("last_accessed_at", String.valueOf(f.lastAccessedAtMs()));
        if (f.sourceEpisodeId() != null) {
            fm.put("source_episode_id", f.sourceEpisodeId());
        }
        if (!f.sourceEpisodeIds().isEmpty()) {
            fm.put("source_episode_ids", MarkdownFrontmatterCodec.encodeList(f.sourceEpisodeIds()));
        }
        if (f.supersededById() != null) {
            fm.put("superseded_by", f.supersededById());
        }
        fm.put("status", f.status().name());
        fm.put("lifecycle_state", f.lifecycleState().name());
        fm.put("valid_from", String.valueOf(f.temporal().validFromMs()));
        if (f.temporal().validUntilMs() != null) {
            fm.put("valid_until", String.valueOf(f.temporal().validUntilMs()));
        }
        fm.put("recorded_at", String.valueOf(f.temporal().recordedAtMs()));
        if (f.temporal().invalidatedAtMs() != null) {
            fm.put("invalidated_at", String.valueOf(f.temporal().invalidatedAtMs()));
        }
        if (f.embeddingModelId() != null) {
            fm.put("embedding_model_id", f.embeddingModelId());
        }
        if (f.embeddingDimensions() > 0) {
            fm.put("embedding_dimensions", String.valueOf(f.embeddingDimensions()));
        }
        fm.put("created_at", String.valueOf(f.createdAtMs()));
        fm.put("updated_at", String.valueOf(f.updatedAtMs()));
        return MarkdownFrontmatterCodec.encode(fm, f.content());
    }

    private MemoryFact decodeFactMarkdown(
            @NonNull String fileName,
            @NonNull String raw,
            @NonNull Map<String, StoredVector> savedVectors) {
        MarkdownFrontmatterCodec.Document doc = MarkdownFrontmatterCodec.decode(raw);
        Map<String, String> fm = doc.frontmatter();
        String fallbackId = fileName.endsWith(".md") ? fileName.substring(0, fileName.length() - 3) : fileName;
        String id = fm.getOrDefault("id", fallbackId);
        MemoryScope scope = MemoryScope.parse(fm.getOrDefault("scope", MemoryScope.GLOBAL.wireValue()));
        MemoryCategory category = parseCategoryOr(fm.get("category"), MemoryCategory.FACT);
        String title = fm.getOrDefault("title", fallbackId);
        String subject = fm.getOrDefault("subject", "");
        String predicate = fm.getOrDefault("predicate", "");
        String objectValue = fm.getOrDefault("object_value", "");
        List<String> tags = MarkdownFrontmatterCodec.decodeList(fm.getOrDefault("tags", "[]"));
        List<String> links = MarkdownFrontmatterCodec.decodeList(fm.getOrDefault("links", "[]"));
        double confidence = parseDoubleOr(fm.get("confidence"), 0.8);
        double importance = parseDoubleOr(fm.get("importance"), 0.5);
        int evidenceCount = parseIntOr(fm.get("evidence_count"), 1);
        int accessCount = parseIntOr(fm.get("access_count"), 0);
        long now = clock.nowMs();
        long createdAt = parseLongOr(fm.get("created_at"), now);
        long updatedAt = parseLongOr(fm.get("updated_at"), createdAt);
        long lastAccessed = parseLongOr(fm.get("last_accessed_at"), updatedAt);
        String sourceEp = fm.get("source_episode_id");
        List<String> sourceEpIds = MarkdownFrontmatterCodec.decodeList(fm.getOrDefault("source_episode_ids", "[]"));
        String supersededBy = fm.get("superseded_by");
        MemoryStatus status = parseStatusOr(fm.get("status"), MemoryStatus.ACTIVE);
        FactLifecycleState lifecycleState = parseLifecycleOr(
                fm.get("lifecycle_state"), FactLifecycleState.fromMemoryStatus(status));
        long validFrom = parseLongOr(fm.get("valid_from"), createdAt);
        Long validUntil = parseNullableLong(fm.get("valid_until"));
        long recordedAt = parseLongOr(fm.get("recorded_at"), createdAt);
        Long invalidatedAt = parseNullableLong(fm.get("invalidated_at"));
        BiTemporalSpan temporal = new BiTemporalSpan(validFrom, validUntil, recordedAt, invalidatedAt);

        StoredVector storedVec = savedVectors.get(id);
        float[] vec = storedVec != null ? storedVec.vector() : null;
        String modelId = fm.get("embedding_model_id");
        if ((modelId == null || modelId.isBlank()) && storedVec != null) {
            modelId = storedVec.modelId();
        }
        int dims = vec != null ? vec.length : parseIntOr(fm.get("embedding_dimensions"), 0);

        return new MemoryFact(
                id, scope, category, title, doc.body(), tags, links,
                confidence, importance, accessCount, lastAccessed,
                sourceEp, supersededBy, vec, status, createdAt, updatedAt,
                subject, predicate, objectValue, evidenceCount,
                temporal, lifecycleState, modelId, dims, sourceEpIds);
    }

    private void saveManifest() {
        try {
            JSONObject obj = new JSONObject();
            obj.put("v", 2);
            obj.put("updatedAtMs", clock.nowMs());
            JSONObject hashes = new JSONObject();
            for (Map.Entry<String, String> e : docHashes.entrySet()) {
                hashes.put(e.getKey(), e.getValue());
            }
            obj.put("hashes", hashes);
            AtomicFileCodec.writeUtf8Atomic(manifestFile, obj.toString());
        } catch (IOException | JSONException ex) {
            logger.e(TAG, "Failed to write manifest.json", ex);
        }
    }

    private void loadVectorsAndRelations() {
        try {
            String raw = AtomicFileCodec.readUtf8OrNull(relationsFile);
            if (raw != null && !raw.isBlank()) {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    graph.upsertRelation(new KnowledgeRelation(
                            o.getString("src"), o.getString("rel"), o.getString("dst"),
                            o.optDouble("conf", 0.8), o.optLong("ts", 0L)));
                }
            }
        } catch (IOException | JSONException ex) {
            logger.e(TAG, "Failed to load relations", ex);
        }
    }

    private void saveRelations() {
        try {
            JSONArray arr = new JSONArray();
            for (KnowledgeRelation r : graph.allRelations()) {
                JSONObject o = new JSONObject();
                o.put("src", r.sourceEntity());
                o.put("rel", r.relationType());
                o.put("dst", r.targetEntity());
                o.put("conf", r.confidence());
                o.put("ts", r.updatedAtMs());
                arr.put(o);
            }
            AtomicFileCodec.writeUtf8Atomic(relationsFile, arr.toString());
        } catch (IOException | JSONException ex) {
            logger.e(TAG, "Failed to save relations", ex);
        }
    }

    private Map<String, StoredVector> loadVectorMap() {
        Map<String, StoredVector> out = new HashMap<>();
        try {
            String raw = AtomicFileCodec.readUtf8OrNull(vectorsFile);
            if (raw == null || raw.isBlank()) {
                return out;
            }
            JSONObject root = new JSONObject(raw);
            JSONArray names = root.names();
            if (names == null) {
                return out;
            }
            for (int i = 0; i < names.length(); i++) {
                String id = names.getString(i);
                Object entry = root.get(id);
                if (entry instanceof JSONArray vecArr) {
                    float[] vec = decodeJsonVector(vecArr);
                    out.put(id, new StoredVector(null, vec.length, vec));
                } else if (entry instanceof JSONObject obj) {
                    JSONArray vecArr = obj.optJSONArray("vec");
                    if (vecArr != null && vecArr.length() > 0) {
                        float[] vec = decodeJsonVector(vecArr);
                        String modelId = obj.has("modelId") && !obj.isNull("modelId")
                                ? obj.optString("modelId", "") : null;
                        if (modelId != null && modelId.isBlank()) {
                            modelId = null;
                        }
                        int dim = obj.optInt("dim", vec.length);
                        out.put(id, new StoredVector(modelId, dim, vec));
                    }
                }
            }
        } catch (IOException | JSONException ex) {
            logger.e(TAG, "Failed to load vectors sidecar", ex);
        }
        return out;
    }

    private void saveVectorMap() {
        try {
            JSONObject root = new JSONObject();
            for (MemoryFact f : factsById.values()) {
                float[] vec = f.embeddingCopy();
                if (vec == null || vec.length == 0) {
                    continue;
                }
                JSONArray arr = new JSONArray();
                for (float v : vec) {
                    arr.put(v);
                }
                JSONObject entry = new JSONObject();
                if (f.embeddingModelId() != null) {
                    entry.put("modelId", f.embeddingModelId());
                }
                entry.put("dim", vec.length);
                entry.put("vec", arr);
                root.put(f.id(), entry);
            }
            AtomicFileCodec.writeUtf8Atomic(vectorsFile, root.toString());
        } catch (IOException | JSONException ex) {
            logger.e(TAG, "Failed to save vectors sidecar", ex);
        }
    }

    private static float[] decodeJsonVector(@NonNull JSONArray vecArr) throws JSONException {
        float[] vec = new float[vecArr.length()];
        for (int j = 0; j < vecArr.length(); j++) {
            vec[j] = (float) vecArr.getDouble(j);
        }
        return vec;
    }

    private void loadConsolidatedMarkers() {
        try {
            String raw = AtomicFileCodec.readUtf8OrNull(episodesStateFile);
            if (raw == null || raw.isBlank()) {
                return;
            }
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                consolidatedEpisodeIds.add(arr.getString(i));
            }
        } catch (IOException | JSONException ex) {
            logger.e(TAG, "Failed to load consolidated markers", ex);
        }
    }

    private void saveConsolidatedMarkers() {
        try {
            JSONArray arr = new JSONArray();
            for (String id : consolidatedEpisodeIds) {
                arr.put(id);
            }
            AtomicFileCodec.writeUtf8Atomic(episodesStateFile, arr.toString());
        } catch (IOException ex) {
            logger.e(TAG, "Failed to save consolidated markers", ex);
        }
    }

    private static double cosineSimilarity(float[] a, float[] b) {
        double dot = 0.0;
        double normA = 0.0;
        double normB = 0.0;
        for (int i = 0; i < a.length; i++) {
            dot += a[i] * b[i];
            normA += a[i] * a[i];
            normB += b[i] * b[i];
        }
        double denom = Math.sqrt(normA) * Math.sqrt(normB);
        return denom <= 1e-9 ? 0.0 : dot / denom;
    }

    private static String sha256Hex(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (NoSuchAlgorithmException e) {
            return String.valueOf(text.hashCode());
        }
    }

    private static String safeSlug(String raw) {
        return raw.replaceAll("[^A-Za-z0-9._-]", "_");
    }

    private static String truncateOneLine(String text, int maxLen) {
        String single = text.replace("\r", " ").replace("\n", " ").trim();
        return single.length() > maxLen ? single.substring(0, maxLen) + "…" : single;
    }

    private static int parseIntOr(@Nullable String s, int def) {
        if (s == null) {
            return def;
        }
        try {
            return Integer.parseInt(s.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static long parseLongOr(@Nullable String s, long def) {
        if (s == null) {
            return def;
        }
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    @Nullable
    private static Long parseNullableLong(@Nullable String s) {
        if (s == null || s.isBlank() || "null".equalsIgnoreCase(s.trim())) {
            return null;
        }
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static double parseDoubleOr(@Nullable String s, double def) {
        if (s == null) {
            return def;
        }
        try {
            return Double.parseDouble(s.trim());
        } catch (NumberFormatException e) {
            return def;
        }
    }

    private static MemoryCategory parseCategoryOr(@Nullable String s, @NonNull MemoryCategory def) {
        if (s == null || s.isBlank()) {
            return def;
        }
        try {
            return MemoryCategory.valueOf(s.trim());
        } catch (IllegalArgumentException e) {
            return def;
        }
    }

    private static MemoryStatus parseStatusOr(@Nullable String s, @NonNull MemoryStatus def) {
        if (s == null || s.isBlank()) {
            return def;
        }
        try {
            return MemoryStatus.valueOf(s.trim());
        } catch (IllegalArgumentException e) {
            return def;
        }
    }

    private static FactLifecycleState parseLifecycleOr(@Nullable String s, @NonNull FactLifecycleState def) {
        if (s == null || s.isBlank()) {
            return def;
        }
        try {
            return FactLifecycleState.valueOf(s.trim());
        } catch (IllegalArgumentException e) {
            return def;
        }
    }

    private static void deleteRecursively(File f) {
        if (!f.exists()) {
            return;
        }
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) {
                    deleteRecursively(c);
                }
            }
        }
        f.delete();
    }
}
