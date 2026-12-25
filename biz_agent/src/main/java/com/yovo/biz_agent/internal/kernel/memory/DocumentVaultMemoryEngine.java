package com.yovo.biz_agent.internal.kernel.memory;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.MemoryStore;
import com.yovo.biz_agent.internal.kernel.storage.AtomicFileCodec;
import com.yovo.biz_agent.model.memory.CoreMemoryBlock;
import com.yovo.biz_agent.model.memory.KnowledgeRelation;
import com.yovo.biz_agent.model.memory.MemoryBackendMode;
import com.yovo.biz_agent.model.memory.MemoryCategory;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.memory.MemoryFact;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryQuery;
import com.yovo.biz_agent.model.memory.MemoryScope;
import com.yovo.biz_agent.model.memory.MemoryStatus;
import com.yovo.biz_agent.model.agent.Modality;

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
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 模式 A：完整本地文档记忆引擎（Claude Code / OpenClaw / Obsidian Local-First Vault 架构）：
 * <ul>
 *   <li>Markdown + YAML Frontmatter 为唯一人类可读真源（RULES.md / MEMORY.md / core/ / topics/ / daily/）</li>
 *   <li>.index/ 派生加速层：崩溃安全 WAL + 中英文 Okapi BM25 倒排 + [[wikilinks]] 双向图谱 + 向量侧车 + SHA-256 指纹自愈重建</li>
 *   <li>防腐化治理：MEMORY.md 硬限 200 行 / 24KB；冲突事实保留 superseded 历史；定期 WAL 压缩</li>
 * </ul>
 */
public final class DocumentVaultMemoryEngine implements MemoryStore {

    private static final String TAG = "DocumentVaultMemory";
    private static final int MEMORY_INDEX_MAX_LINES = 200;
    private static final int MEMORY_INDEX_MAX_BYTES = 24 * 1024;
    private static final DateTimeFormatter DAY_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);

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

    private final Bm25InvertedIndex bm25 = new Bm25InvertedIndex();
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
        bm25.clear();
        factsById.clear();
        docHashes.clear();
        Map<String, float[]> savedVectors = loadVectorMap();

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
                    if (fact.status() == MemoryStatus.ACTIVE) {
                        bm25.index(fact.id(), fact.title() + " " + fact.content() + " " + String.join(" ", fact.tags()));
                        List<String> allLinks = new ArrayList<>(fact.links());
                        allLinks.addAll(BacklinkGraph.extractWikiLinks(fact.content()));
                        graph.updateDocumentLinks(fact.title(), allLinks);
                    }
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
            if (fact.status() == MemoryStatus.ACTIVE) {
                bm25.index(fact.id(), fact.title() + " " + fact.content() + " " + String.join(" ", fact.tags()));
                List<String> allLinks = new ArrayList<>(fact.links());
                allLinks.addAll(BacklinkGraph.extractWikiLinks(fact.content()));
                graph.updateDocumentLinks(fact.title(), allLinks);
            } else {
                bm25.remove(fact.id());
            }
            if (fact.embeddingCopy() != null) {
                saveVectorMap();
            }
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
            if (f.status() != MemoryStatus.ACTIVE) {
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
        MemoryFact updated = new MemoryFact(
                existing.id(), existing.scope(), existing.category(), existing.title(), existing.content(),
                existing.tags(), existing.links(), existing.confidence(), existing.importance(),
                existing.accessCount(), existing.lastAccessedAtMs(), existing.sourceEpisodeId(),
                newFactId, existing.embeddingCopy(), MemoryStatus.SUPERSEDED,
                existing.createdAtMs(), nowMs);
        upsertFact(updated);
    }

    @Override
    public synchronized void deleteFact(@NonNull String factId) {
        ensureInitialized();
        MemoryFact removed = factsById.remove(factId);
        bm25.remove(factId);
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

    @Override
    public synchronized void recordFactAccess(@NonNull String factId, long accessedAtMs) {
        ensureInitialized();
        MemoryFact f = factsById.get(factId);
        if (f == null) {
            return;
        }
        MemoryFact touched = new MemoryFact(
                f.id(), f.scope(), f.category(), f.title(), f.content(),
                f.tags(), f.links(), f.confidence(), f.importance(),
                f.accessCount() + 1, accessedAtMs, f.sourceEpisodeId(),
                f.supersededById(), f.embeddingCopy(), f.status(),
                f.createdAtMs(), f.updatedAtMs());
        factsById.put(factId, touched);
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
        List<Bm25InvertedIndex.ScoredDoc> hits = bm25.search(query.queryText(), limit * 2);
        List<MemoryHit> out = new ArrayList<>();
        for (Bm25InvertedIndex.ScoredDoc h : hits) {
            MemoryFact fact = factsById.get(h.docId());
            if (fact == null || fact.status() != MemoryStatus.ACTIVE) {
                continue;
            }
            if (!query.scopes().isEmpty() && !query.scopes().contains(fact.scope())) {
                continue;
            }
            out.add(new MemoryHit(fact, h.score(), "vault_bm25"));
            if (out.size() >= limit) {
                break;
            }
        }
        return List.copyOf(out);
    }

    @NonNull
    @Override
    public synchronized List<MemoryHit> searchVector(@NonNull MemoryQuery query, int limit) {
        ensureInitialized();
        float[] qVec = query.queryEmbeddingCopy();
        if (qVec == null || qVec.length == 0) {
            return List.of();
        }
        List<MemoryHit> scored = new ArrayList<>();
        for (MemoryFact fact : factsById.values()) {
            if (fact.status() != MemoryStatus.ACTIVE) {
                continue;
            }
            if (!query.scopes().isEmpty() && !query.scopes().contains(fact.scope())) {
                continue;
            }
            float[] fVec = fact.embeddingCopy();
            if (fVec == null || fVec.length != qVec.length) {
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
        List<MemoryHit> seedHits = searchLexical(query, 3);
        Set<String> seedTitles = new HashSet<>();
        Set<String> seenIds = new HashSet<>();
        for (MemoryHit h : seedHits) {
            seedTitles.add(h.fact().title());
            seenIds.add(h.fact().id());
        }
        Set<String> neighborKeys = new HashSet<>();
        for (String title : seedTitles) {
            neighborKeys.addAll(graph.oneHopNeighbors(title));
        }
        // 也直接用查询词元探测实体邻域
        for (String tok : HybridTokenizer.tokenize(query.queryText())) {
            neighborKeys.addAll(graph.oneHopNeighbors(tok));
        }
        if (neighborKeys.isEmpty()) {
            return List.of();
        }
        List<MemoryHit> out = new ArrayList<>();
        for (MemoryFact fact : factsById.values()) {
            if (fact.status() != MemoryStatus.ACTIVE || seenIds.contains(fact.id())) {
                continue;
            }
            if (!query.scopes().isEmpty() && !query.scopes().contains(fact.scope())) {
                continue;
            }
            String normTitle = BacklinkGraph.normalize(fact.title());
            if (neighborKeys.contains(normTitle)) {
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
        bm25.clear();
        graph.clear();
        factsById.clear();
        docHashes.clear();
        consolidatedEpisodeIds.clear();
        deleteRecursively(vaultDir);
        initialized = true;
    }

    /** 维护 MEMORY.md 路由总表，严格守卫 <=200 行 / 24KB 防记忆腐化红线。 */
    private void refreshMemoryIndexFile() {
        List<MemoryFact> active = listActiveFacts(null);
        active = new ArrayList<>(active);
        active.sort(Comparator.comparingDouble(MemoryFact::importance).reversed()
                .thenComparing(Comparator.comparingLong(MemoryFact::lastAccessedAtMs).reversed()));
        StringBuilder sb = new StringBuilder();
        sb.append("# Curated Memory Index\n\n");
        int lines = 2;
        for (MemoryFact f : active) {
            String line = "- [[" + f.title() + "]] (" + f.category().name().toLowerCase()
                    + "): " + truncateOneLine(f.content(), 100) + "\n";
            if (lines + 1 > MEMORY_INDEX_MAX_LINES
                    || sb.toString().getBytes(StandardCharsets.UTF_8).length + line.getBytes(StandardCharsets.UTF_8).length > MEMORY_INDEX_MAX_BYTES) {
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
        fm.put("tags", MarkdownFrontmatterCodec.encodeList(f.tags()));
        fm.put("links", MarkdownFrontmatterCodec.encodeList(f.links()));
        fm.put("confidence", String.valueOf(f.confidence()));
        fm.put("importance", String.valueOf(f.importance()));
        fm.put("access_count", String.valueOf(f.accessCount()));
        fm.put("last_accessed_at", String.valueOf(f.lastAccessedAtMs()));
        if (f.sourceEpisodeId() != null) {
            fm.put("source_episode_id", f.sourceEpisodeId());
        }
        if (f.supersededById() != null) {
            fm.put("superseded_by", f.supersededById());
        }
        fm.put("status", f.status().name());
        fm.put("created_at", String.valueOf(f.createdAtMs()));
        fm.put("updated_at", String.valueOf(f.updatedAtMs()));
        return MarkdownFrontmatterCodec.encode(fm, f.content());
    }

    private MemoryFact decodeFactMarkdown(
            @NonNull String fileName,
            @NonNull String raw,
            @NonNull Map<String, float[]> savedVectors) {
        MarkdownFrontmatterCodec.Document doc = MarkdownFrontmatterCodec.decode(raw);
        Map<String, String> fm = doc.frontmatter();
        String fallbackId = fileName.endsWith(".md") ? fileName.substring(0, fileName.length() - 3) : fileName;
        String id = fm.getOrDefault("id", fallbackId);
        MemoryScope scope = MemoryScope.parse(fm.getOrDefault("scope", MemoryScope.GLOBAL.wireValue()));
        MemoryCategory category = MemoryCategory.valueOf(fm.getOrDefault("category", MemoryCategory.FACT.name()));
        String title = fm.getOrDefault("title", fallbackId);
        List<String> tags = MarkdownFrontmatterCodec.decodeList(fm.getOrDefault("tags", "[]"));
        List<String> links = MarkdownFrontmatterCodec.decodeList(fm.getOrDefault("links", "[]"));
        double confidence = parseDoubleOr(fm.get("confidence"), 0.8);
        double importance = parseDoubleOr(fm.get("importance"), 0.5);
        int accessCount = parseIntOr(fm.get("access_count"), 0);
        long lastAccessed = parseLongOr(fm.get("last_accessed_at"), clock.nowMs());
        String sourceEp = fm.get("source_episode_id");
        String supersededBy = fm.get("superseded_by");
        MemoryStatus status = MemoryStatus.valueOf(fm.getOrDefault("status", MemoryStatus.ACTIVE.name()));
        long createdAt = parseLongOr(fm.get("created_at"), clock.nowMs());
        long updatedAt = parseLongOr(fm.get("updated_at"), createdAt);
        return new MemoryFact(
                id, scope, category, title, doc.body(), tags, links,
                confidence, importance, accessCount, lastAccessed,
                sourceEp, supersededBy, savedVectors.get(id), status, createdAt, updatedAt);
    }

    private void saveManifest() {
        try {
            JSONObject obj = new JSONObject();
            obj.put("v", 1);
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

    private Map<String, float[]> loadVectorMap() {
        Map<String, float[]> out = new HashMap<>();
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
                JSONArray vecArr = root.getJSONArray(id);
                float[] vec = new float[vecArr.length()];
                for (int j = 0; j < vecArr.length(); j++) {
                    vec[j] = (float) vecArr.getDouble(j);
                }
                out.put(id, vec);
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
                root.put(f.id(), arr);
            }
            AtomicFileCodec.writeUtf8Atomic(vectorsFile, root.toString());
        } catch (IOException | JSONException ex) {
            logger.e(TAG, "Failed to save vectors sidecar", ex);
        }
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
        if (s == null) return def;
        try { return Integer.parseInt(s.trim()); } catch (NumberFormatException e) { return def; }
    }

    private static long parseLongOr(@Nullable String s, long def) {
        if (s == null) return def;
        try { return Long.parseLong(s.trim()); } catch (NumberFormatException e) { return def; }
    }

    private static double parseDoubleOr(@Nullable String s, double def) {
        if (s == null) return def;
        try { return Double.parseDouble(s.trim()); } catch (NumberFormatException e) { return def; }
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
