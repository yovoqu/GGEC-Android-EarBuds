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

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;

/**
 * 纯文本本地文档记忆引擎（Local-First Vault 架构）：
 * <ul>
 *   <li>Markdown + YAML Frontmatter 为唯一人类可读真源（RULES.md / MEMORY.md / core/ / topics/ / daily/）</li>
 *   <li>.index/ 派生加速层：可重放崩溃安全 WAL + 跨进程文件锁 + 中英文 Okapi BM25 倒排（活跃/历史双索引）
 *       + [[wikilinks]] 双向图谱 + 增量二进制向量文件 vectors.bin + SHA-256 指纹自愈重建</li>
 *   <li>双时态非破坏性演进：支持 {@code asOfTimestampMs} 历史时间点回溯与按主题级联遗忘</li>
 * </ul>
 */
public final class DocumentVaultMemoryEngine implements MemoryStore, BiTemporalFactStore, AutoCloseable {

    private static final String TAG = "DocumentVaultMemory";
    private static final int MEMORY_INDEX_MAX_LINES = 200;
    private static final int MEMORY_INDEX_MAX_BYTES = 24 * 1024;
    private static final int ACCESS_FLUSH_THRESHOLD = 20;

    // vectors.bin 紧凑小端二进制格式
    private static final int VECTOR_MAGIC = 0x59564543; // "YVEC"
    private static final int VECTOR_FORMAT = 1;
    private static final byte VECTOR_OP_PUT = 1;
    private static final byte VECTOR_OP_DELETE = 2;
    private static final int VECTOR_COMPACT_MIN_RECORDS = 64;
    private static final int VECTOR_COMPACT_RATIO = 3;

    private static final DateTimeFormatter DAY_FMT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd").withZone(ZoneOffset.UTC);

    private static final ConcurrentHashMap<String, ReentrantLock> IN_JVM_VAULT_LOCKS = new ConcurrentHashMap<>();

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
    private final File vectorsBinFile;
    private final File episodesStateFile;
    private final File watermarkStateFile;
    private final File vaultLockFile;
    private final String canonicalVaultKey;
    private final VaultWal wal;
    private final AgentClock clock;
    private final AgentLogger logger;

    private final Bm25InvertedIndex activeBm25 = new Bm25InvertedIndex();
    private final Bm25InvertedIndex historicalBm25 = new Bm25InvertedIndex();
    private final BacklinkGraph graph = new BacklinkGraph();
    private final Map<String, MemoryFact> factsById = new LinkedHashMap<>();
    private final Map<String, StoredVector> vectorIndex = new HashMap<>();
    private final Map<String, String> docHashes = new HashMap<>();
    private final Set<String> consolidatedEpisodeIds = new HashSet<>();
    private final Set<String> dirtyAccessFactIds = new LinkedHashSet<>();

    private int vectorFileRecords;
    private boolean initialized;
    private int lockDepth;
    @Nullable
    private RandomAccessFile activeLockRaf;
    @Nullable
    private FileLock activeFileLock;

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
        this.vectorsBinFile = new File(indexDir, "vectors.bin");
        this.episodesStateFile = new File(indexDir, "episodes_consolidated.json");
        this.watermarkStateFile = new File(indexDir, "consolidation_watermark.json");
        this.vaultLockFile = new File(indexDir, ".vault.lock");
        this.canonicalVaultKey = resolveCanonicalKey(vaultDir);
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
        acquireVaultLock();
        try {
            if (initialized) {
                return;
            }
            initialized = true;
            loadConsolidatedMarkers();
            loadRelations();
            loadVectorBinaryStore();
            loadFactsFromMarkdownTruth();
            replayWalIfNeeded();
            saveManifest();
        } finally {
            releaseVaultLock();
        }
    }

    /** 显式从 Markdown 真源增量同步或自愈重建全部 .index/ 派生索引（支持外部手工编辑 .md）。 */
    public synchronized void rebuildOrSyncFromMarkdownTruth() {
        acquireVaultLock();
        try {
            initialized = true;
            graph.clear();
            loadRelations();
            loadVectorBinaryStore();
            loadFactsFromMarkdownTruth();
            saveManifest();
        } finally {
            releaseVaultLock();
        }
    }

    private void loadFactsFromMarkdownTruth() {
        activeBm25.clear();
        historicalBm25.clear();
        graph.clearDocumentLinks();
        factsById.clear();
        docHashes.clear();
        dirtyAccessFactIds.clear();

        File[] files = topicsDir.listFiles((dir, name) -> name.endsWith(".md"));
        if (files != null) {
            for (File f : files) {
                try {
                    String raw = AtomicFileCodec.readUtf8OrNull(f);
                    if (raw == null || raw.isBlank()) {
                        continue;
                    }
                    docHashes.put(f.getName(), sha256Hex(raw));
                    MemoryFact fact = decodeFactMarkdown(f.getName(), raw, vectorIndex);
                    factsById.put(fact.id(), fact);
                    indexFactInMemory(fact);
                } catch (IOException ex) {
                    logger.e(TAG, "Failed to load topic file: " + f.getName(), ex);
                }
            }
        }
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
        acquireVaultLock();
        try {
            Map<String, String> fm = new LinkedHashMap<>();
            fm.put("type", "procedural_rules");
            fm.put("updated_at", String.valueOf(clock.nowMs()));
            String content = MarkdownFrontmatterCodec.encode(fm, rulesMarkdown);
            AtomicFileCodec.writeUtf8Atomic(rulesFile, content);
        } catch (IOException ex) {
            logger.e(TAG, "Failed to write RULES.md", ex);
        } finally {
            releaseVaultLock();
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
        acquireVaultLock();
        try {
            String payload = encodeCorePayload(block);
            String tx = wal.begin(VaultWal.OP_UPSERT_CORE, block.key(), payload);
            writeCoreBlockDirect(block);
            wal.commit(tx);
        } catch (IOException | JSONException ex) {
            logger.e(TAG, "Failed to save core block " + block.key(), ex);
        } finally {
            releaseVaultLock();
        }
    }

    private void writeCoreBlockDirect(@NonNull CoreMemoryBlock block) throws IOException {
        Map<String, String> fm = new LinkedHashMap<>();
        fm.put("key", block.key());
        fm.put("max_chars", String.valueOf(block.maxChars()));
        fm.put("updated_at", String.valueOf(block.updatedAtMs()));
        AtomicFileCodec.writeUtf8Atomic(coreBlockFile(block.key()),
                MarkdownFrontmatterCodec.encode(fm, block.content()));
    }

    @Override
    public synchronized void appendEpisode(@NonNull MemoryEpisode episode) {
        ensureInitialized();
        acquireVaultLock();
        try {
            String payload = encodeEpisodePayload(episode);
            String tx = wal.begin(VaultWal.OP_APPEND_EPISODE, episode.id(), payload);
            appendEpisodeDirect(episode, false);
            wal.commit(tx);
        } catch (IOException | JSONException ex) {
            logger.e(TAG, "Failed to append daily episode", ex);
        } finally {
            releaseVaultLock();
        }
    }

    private void appendEpisodeDirect(@NonNull MemoryEpisode episode, boolean checkDuplicate)
            throws IOException, JSONException {
        String day = DAY_FMT.format(Instant.ofEpochMilli(episode.createdAtMs()));
        File dayFile = new File(dailyDir, day + ".md");
        if (!dayFile.exists()) {
            Map<String, String> fm = new LinkedHashMap<>();
            fm.put("date", day);
            fm.put("type", "daily_episodes");
            AtomicFileCodec.writeUtf8Atomic(dayFile,
                    MarkdownFrontmatterCodec.encode(fm, "# Daily Memory Log: " + day));
        } else if (checkDuplicate && dailyFileContainsEpisodeId(dayFile, episode.id())) {
            return;
        }
        JSONObject meta = new JSONObject();
        meta.put("id", episode.id());
        meta.put("sessionId", episode.sessionId());
        meta.put("agentId", episode.agentId());
        meta.put("modality", episode.modality().name());
        meta.put("role", episode.role());
        meta.put("importance", episode.importance());
        meta.put("ts", episode.createdAtMs());
        String safeRole = sanitizeBracketHeader(episode.role());
        String safeAgent = sanitizeBracketHeader(episode.agentId());
        String entry = "- [" + safeRole + "@" + safeAgent + "] "
                + escapeEpisodeContent(episode.content())
                + " <!-- ep:" + meta + " -->";
        AtomicFileCodec.appendLineFsync(dayFile, entry);
        if (episode.consolidated() && consolidatedEpisodeIds.add(episode.id())) {
            saveConsolidatedMarkers();
        }
    }

    @NonNull
    @Override
    public synchronized List<MemoryEpisode> listUnconsolidatedEpisodes(int limit) {
        ensureInitialized();
        if (limit <= 0) {
            return List.of();
        }
        return scanEpisodesDescending(limit, true);
    }

    @Override
    public synchronized void markEpisodesConsolidated(@NonNull List<String> episodeIds) {
        ensureInitialized();
        if (episodeIds.isEmpty()) {
            return;
        }
        acquireVaultLock();
        try {
            if (consolidatedEpisodeIds.addAll(episodeIds)) {
                saveConsolidatedMarkers();
            }
        } finally {
            releaseVaultLock();
        }
    }

    @NonNull
    @Override
    public synchronized List<MemoryEpisode> listAllEpisodes(int limit) {
        ensureInitialized();
        if (limit <= 0) {
            return List.of();
        }
        return scanEpisodesDescending(limit, false);
    }

    /**
     * 按日期文件倒序且单文件内行倒序扫描情景日志，避免单日超过 200 条已巩固记录时隐藏新未巩固记录。
     */
    @NonNull
    private List<MemoryEpisode> scanEpisodesDescending(int limit, boolean onlyUnconsolidated) {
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
                if (raw == null || raw.isEmpty()) {
                    continue;
                }
                String[] lines = raw.split("\n");
                for (int i = lines.length - 1; i >= 0; i--) {
                    MemoryEpisode ep = parseEpisodeLine(lines[i]);
                    if (ep == null) {
                        continue;
                    }
                    if (onlyUnconsolidated && ep.consolidated()) {
                        continue;
                    }
                    out.add(ep);
                    if (out.size() >= limit) {
                        return List.copyOf(out);
                    }
                }
            } catch (IOException ex) {
                logger.e(TAG, "Failed to parse daily file " + f.getName(), ex);
            }
        }
        return List.copyOf(out);
    }

    @Nullable
    private MemoryEpisode parseEpisodeLine(@NonNull String line) {
        int start = line.indexOf("<!-- ep:");
        int end = line.lastIndexOf("-->");
        if (start < 0 || end <= start + 8) {
            return null;
        }
        try {
            String jsonStr = line.substring(start + 8, end).trim();
            JSONObject meta = new JSONObject(jsonStr);
            String id = meta.getString("id");
            int headerOpen = line.indexOf("- [");
            int textStart = headerOpen >= 0 ? line.indexOf("] ", headerOpen + 3) : line.indexOf("] ");
            String escapedContent = (textStart >= 0 && textStart + 2 <= start)
                    ? line.substring(textStart + 2, start).trim()
                    : "";
            String content = unescapeEpisodeContent(escapedContent);
            return new MemoryEpisode(
                    id,
                    meta.optString("sessionId", ""),
                    meta.optString("agentId", ""),
                    Modality.valueOf(meta.optString("modality", Modality.TEXT.name())),
                    meta.optString("role", "user"),
                    content,
                    meta.optDouble("importance", 0.5),
                    consolidatedEpisodeIds.contains(id),
                    meta.optLong("ts", 0L));
        } catch (JSONException | IllegalArgumentException ex) {
            logger.w(TAG, "Skipped malformed episode line: " + ex.getMessage());
            return null;
        }
    }

    private boolean dailyFileContainsEpisodeId(@NonNull File dayFile, @NonNull String episodeId) {
        try {
            String raw = AtomicFileCodec.readUtf8OrNull(dayFile);
            if (raw == null || raw.isEmpty()) {
                return false;
            }
            for (String line : raw.split("\n")) {
                MemoryEpisode ep = parseEpisodeLine(line);
                if (ep != null && episodeId.equals(ep.id())) {
                    return true;
                }
            }
        } catch (IOException ex) {
            logger.w(TAG, "Failed to scan daily file for duplicate id: " + dayFile.getName());
        }
        return false;
    }

    @Override
    public synchronized void upsertFact(@NonNull MemoryFact fact) {
        ensureInitialized();
        acquireVaultLock();
        try {
            String payload = encodeFactPayload(fact);
            String tx = wal.begin(VaultWal.OP_UPSERT_FACT, fact.id(), payload);
            applyUpsertFactDirect(fact, true);
            wal.commit(tx);
        } catch (IOException | JSONException ex) {
            logger.e(TAG, "Failed to upsert fact id=" + fact.id(), ex);
        } finally {
            releaseVaultLock();
        }
    }

    private void applyUpsertFactDirect(@NonNull MemoryFact fact, boolean updateDerivedFiles) throws IOException {
        File topicFile = topicFile(fact);
        String markdown = encodeFactMarkdown(fact);
        AtomicFileCodec.writeUtf8Atomic(topicFile, markdown);
        docHashes.put(topicFile.getName(), sha256Hex(markdown));

        MemoryFact previous = factsById.put(fact.id(), fact);
        dirtyAccessFactIds.remove(fact.id());
        if (previous != null && !previous.title().equals(fact.title())) {
            graph.removeDocumentLinks(previous.title());
        }
        indexFactInMemory(fact);

        float[] nextVec = fact.embeddingCopy();
        updateVectorEntryIncremental(fact.id(), fact.embeddingModelId(), nextVec, previous);

        if (updateDerivedFiles) {
            refreshMemoryIndexFile();
            saveManifest();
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
    @Override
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
            @NonNull String priorFactId,
            @NonNull String replacementFactId,
            long nowMs) {
        ensureInitialized();
        MemoryFact existing = factsById.get(priorFactId);
        if (existing == null) {
            return;
        }
        MemoryFact updated = existing.withSuperseded(replacementFactId, nowMs, nowMs);
        upsertFact(updated);
    }

    @Override
    public synchronized void deleteFact(@NonNull String factId) {
        ensureInitialized();
        acquireVaultLock();
        try {
            String payload = new JSONObject().put("id", factId).toString();
            String tx = wal.begin(VaultWal.OP_DELETE_FACT, factId, payload);
            applyDeleteFactDirect(factId, true);
            wal.commit(tx);
        } catch (JSONException ex) {
            logger.e(TAG, "Failed to encode delete WAL payload for id=" + factId, ex);
        } finally {
            releaseVaultLock();
        }
    }

    private void applyDeleteFactDirect(@NonNull String factId, boolean updateDerivedFiles) {
        MemoryFact removed = factsById.remove(factId);
        dirtyAccessFactIds.remove(factId);
        activeBm25.remove(factId);
        historicalBm25.remove(factId);
        if (removed != null) {
            graph.removeDocumentLinks(removed.title());
            File f = topicFile(removed);
            if (f.exists()) {
                f.delete();
            }
            docHashes.remove(f.getName());
        } else {
            File fallback = new File(topicsDir, safeSlug(factId) + ".md");
            if (fallback.exists()) {
                fallback.delete();
            }
            docHashes.remove(fallback.getName());
        }
        if (vectorIndex.remove(factId) != null) {
            appendVectorDeleteRecord(factId);
        }
        if (updateDerivedFiles) {
            saveRelations();
            refreshMemoryIndexFile();
            saveManifest();
        }
    }

    /** 级联清理与主题匹配的图谱边与反向链接。 */
    @Override
    public synchronized int removeRelationsMatching(@NonNull String topic) {
        ensureInitialized();
        acquireVaultLock();
        try {
            int removed = graph.removeMatchingTopic(BacklinkGraph.normalize(topic));
            if (removed > 0) {
                saveRelations();
            }
            return removed;
        } finally {
            releaseVaultLock();
        }
    }

    @Override
    public synchronized void recordFactAccess(@NonNull String factId, long accessedAtMs) {
        ensureInitialized();
        MemoryFact f = factsById.get(factId);
        if (f == null) {
            return;
        }
        factsById.put(factId, f.withAccess(accessedAtMs));
        dirtyAccessFactIds.add(factId);
        if (dirtyAccessFactIds.size() >= ACCESS_FLUSH_THRESHOLD) {
            flushAccess();
        }
    }

    /** 批量落盘挂起的事实访问计数与最近访问时间。 */
    public synchronized void flushAccess() {
        if (dirtyAccessFactIds.isEmpty()) {
            return;
        }
        acquireVaultLock();
        try {
            boolean wroteAny = false;
            for (String factId : new ArrayList<>(dirtyAccessFactIds)) {
                MemoryFact fact = factsById.get(factId);
                if (fact == null) {
                    continue;
                }
                File topicFile = topicFile(fact);
                String markdown = encodeFactMarkdown(fact);
                AtomicFileCodec.writeUtf8Atomic(topicFile, markdown);
                docHashes.put(topicFile.getName(), sha256Hex(markdown));
                wroteAny = true;
            }
            dirtyAccessFactIds.clear();
            if (wroteAny) {
                saveManifest();
            }
        } catch (IOException ex) {
            logger.e(TAG, "Failed to flush fact access metadata", ex);
        } finally {
            releaseVaultLock();
        }
    }

    @Override
    public synchronized void upsertRelation(@NonNull KnowledgeRelation relation) {
        ensureInitialized();
        acquireVaultLock();
        try {
            String payload = encodeRelationPayload(relation);
            String tx = wal.begin(VaultWal.OP_UPSERT_RELATION, relation.sourceEntity(), payload);
            graph.upsertRelation(relation);
            saveRelations();
            wal.commit(tx);
        } catch (JSONException ex) {
            logger.e(TAG, "Failed to upsert relation", ex);
        } finally {
            releaseVaultLock();
        }
    }

    @Override
    public synchronized void invalidateRelation(
            @NonNull String subject,
            @NonNull String predicate,
            @NonNull String objectValue,
            long invalidatedAtMs) {
        ensureInitialized();
        acquireVaultLock();
        try {
            String payload = new JSONObject()
                    .put("src", subject)
                    .put("rel", predicate)
                    .put("dst", objectValue)
                    .put("invalidatedAtMs", invalidatedAtMs)
                    .toString();
            String tx = wal.begin(VaultWal.OP_INVALIDATE_RELATION, subject, payload);
            boolean removed = graph.invalidateRelation(subject, predicate, objectValue, invalidatedAtMs);
            if (removed) {
                saveRelations();
            }
            wal.commit(tx);
        } catch (JSONException ex) {
            logger.e(TAG, "Failed to invalidate relation", ex);
        } finally {
            releaseVaultLock();
        }
    }

    @NonNull
    @Override
    public synchronized List<KnowledgeRelation> findNeighbors(@NonNull String entityName) {
        ensureInitialized();
        return graph.relationsFor(entityName, null);
    }

    @NonNull
    @Override
    public synchronized List<KnowledgeRelation> findNeighborsAsOf(
            @NonNull String entityName,
            @Nullable Long asOfTimestampMs) {
        ensureInitialized();
        return graph.relationsFor(entityName, asOfTimestampMs);
    }

    @Override
    public synchronized long loadConsolidationWatermarkMs() {
        ensureInitialized();
        try {
            String raw = AtomicFileCodec.readUtf8OrNull(watermarkStateFile);
            if (raw == null || raw.isBlank()) {
                return 0L;
            }
            JSONObject obj = new JSONObject(raw);
            return Math.max(0L, obj.optLong("watermarkMs", 0L));
        } catch (IOException | JSONException ex) {
            logger.w(TAG, "Failed to read consolidation watermark: " + ex.getMessage());
            return 0L;
        }
    }

    @Override
    public synchronized void saveConsolidationWatermarkMs(long watermarkTimestampMs) {
        if (watermarkTimestampMs <= 0L) {
            return;
        }
        ensureInitialized();
        acquireVaultLock();
        try {
            long current = loadConsolidationWatermarkMs();
            if (watermarkTimestampMs <= current) {
                return;
            }
            JSONObject obj = new JSONObject()
                    .put("watermarkMs", watermarkTimestampMs)
                    .put("updatedAtMs", clock.nowMs());
            AtomicFileCodec.writeUtf8Atomic(watermarkStateFile, obj.toString());
        } catch (IOException | JSONException ex) {
            logger.w(TAG, "Failed to save consolidation watermark: " + ex.getMessage());
        } finally {
            releaseVaultLock();
        }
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
        if (limit <= 0) {
            return List.of();
        }
        Long asOf = query.asOfTimestampMs();
        Map<String, Double> candidateScores = new LinkedHashMap<>();
        boolean scopeFiltered = !query.scopes().isEmpty();
        int activeScanLimit = scopeFiltered
                ? Math.max(activeBm25.documentCount(), Math.max(limit * 3, 20))
                : Math.max(limit * 3, 20);
        for (Bm25InvertedIndex.ScoredDoc h : activeBm25.search(query.queryText(), activeScanLimit)) {
            candidateScores.merge(h.docId(), h.score(), Math::max);
        }
        if (asOf != null) {
            int histScanLimit = scopeFiltered
                    ? Math.max(historicalBm25.documentCount(), Math.max(limit * 3, 20))
                    : Math.max(limit * 3, 20);
            for (Bm25InvertedIndex.ScoredDoc h : historicalBm25.search(query.queryText(), histScanLimit)) {
                candidateScores.merge(h.docId(), h.score(), Math::max);
            }
        }
        List<MemoryHit> out = new ArrayList<>();
        for (Map.Entry<String, Double> entry : candidateScores.entrySet()) {
            MemoryFact fact = factsById.get(entry.getKey());
            if (fact == null || !matchesTemporalFilter(fact, asOf)) {
                continue;
            }
            if (scopeFiltered && !query.scopes().contains(fact.scope())) {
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
        if (!query.includeGraphNeighbors() || limit <= 0) {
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
            neighborKeys.addAll(graph.oneHopNeighbors(title, asOf));
        }
        for (String tok : HybridTokenizer.tokenize(query.queryText())) {
            neighborKeys.addAll(graph.oneHopNeighbors(tok, asOf));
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
            }
        }
        out.sort(Comparator.comparingDouble(MemoryHit::score).reversed());
        return out.size() > limit ? List.copyOf(out.subList(0, limit)) : List.copyOf(out);
    }

    @Override
    public synchronized void compact(long nowMs) {
        ensureInitialized();
        acquireVaultLock();
        try {
            flushAccess();
            compactVectorBinaryStore();
            wal.compact();
            refreshMemoryIndexFile();
            saveManifest();
            saveRelations();
        } finally {
            releaseVaultLock();
        }
    }

    @Override
    public synchronized void clearAll() {
        acquireVaultLock();
        try {
            activeBm25.clear();
            historicalBm25.clear();
            graph.clear();
            factsById.clear();
            vectorIndex.clear();
            docHashes.clear();
            consolidatedEpisodeIds.clear();
            dirtyAccessFactIds.clear();
            vectorFileRecords = 0;
        } finally {
            releaseVaultLock();
        }
        deleteRecursively(vaultDir);
        initialized = true;
    }

    @Override
    public synchronized void close() {
        flushAccess();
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

    // ---- WAL Replay & Payload Encoding ----

    private void replayWalIfNeeded() {
        List<VaultWal.PendingEntry> pending = wal.readUncommitted();
        if (pending.isEmpty()) {
            return;
        }
        logger.w(TAG, "Replaying " + pending.size() + " uncommitted WAL entries");
        boolean relationsDirty = false;
        boolean factsDirty = false;
        for (VaultWal.PendingEntry entry : pending) {
            try {
                switch (entry.op()) {
                    case VaultWal.OP_UPSERT_FACT -> {
                        MemoryFact fact = decodeFactPayload(entry.payloadJson(), vectorIndex);
                        if (fact != null) {
                            applyUpsertFactDirect(fact, false);
                            factsDirty = true;
                        }
                    }
                    case VaultWal.OP_DELETE_FACT -> {
                        String id = entry.targetId();
                        if (!entry.payloadJson().isBlank()) {
                            JSONObject obj = new JSONObject(entry.payloadJson());
                            id = obj.optString("id", id);
                        }
                        if (!id.isBlank()) {
                            applyDeleteFactDirect(id, false);
                            factsDirty = true;
                            relationsDirty = true;
                        }
                    }
                    case VaultWal.OP_APPEND_EPISODE -> {
                        MemoryEpisode ep = decodeEpisodePayload(entry.payloadJson());
                        if (ep != null) {
                            appendEpisodeDirect(ep, true);
                        }
                    }
                    case VaultWal.OP_UPSERT_CORE -> {
                        CoreMemoryBlock block = decodeCorePayload(entry.payloadJson());
                        if (block != null) {
                            writeCoreBlockDirect(block);
                        }
                    }
                    case VaultWal.OP_UPSERT_RELATION -> {
                        KnowledgeRelation rel = decodeRelationPayload(entry.payloadJson());
                        if (rel != null) {
                            graph.upsertRelation(rel);
                            relationsDirty = true;
                        }
                    }
                    case VaultWal.OP_INVALIDATE_RELATION -> {
                        JSONObject obj = new JSONObject(entry.payloadJson());
                        String src = obj.optString("src", "");
                        String rel = obj.optString("rel", "");
                        String dst = obj.optString("dst", "");
                        long invalidatedAt = obj.optLong("invalidatedAtMs", clock.nowMs());
                        if (!src.isBlank() && !rel.isBlank() && !dst.isBlank()) {
                            graph.invalidateRelation(src, rel, dst, invalidatedAt);
                            relationsDirty = true;
                        }
                    }
                    default -> logger.w(TAG, "Ignoring unknown WAL op=" + entry.op());
                }
            } catch (IOException | JSONException | IllegalArgumentException ex) {
                logger.e(TAG, "Failed to replay WAL entry op=" + entry.op() + " target=" + entry.targetId(), ex);
            }
        }
        if (relationsDirty) {
            saveRelations();
        }
        if (factsDirty) {
            refreshMemoryIndexFile();
        }
        wal.compact();
    }

    private static String encodeFactPayload(@NonNull MemoryFact f) throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", f.id());
        o.put("scope", f.scope().wireValue());
        o.put("category", f.category().name());
        o.put("title", f.title());
        o.put("content", f.content());
        o.put("subject", f.subject());
        o.put("predicate", f.predicate());
        o.put("objectValue", f.objectValue());
        o.put("tags", new JSONArray(f.tags()));
        o.put("links", new JSONArray(f.links()));
        o.put("confidence", f.confidence());
        o.put("importance", f.importance());
        o.put("evidenceCount", f.evidenceCount());
        o.put("accessCount", f.accessCount());
        o.put("lastAccessedAtMs", f.lastAccessedAtMs());
        if (f.sourceEpisodeId() != null) {
            o.put("sourceEpisodeId", f.sourceEpisodeId());
        }
        o.put("sourceEpisodeIds", new JSONArray(f.sourceEpisodeIds()));
        if (f.supersededById() != null) {
            o.put("supersededById", f.supersededById());
        }
        o.put("status", f.status().name());
        o.put("lifecycleState", f.lifecycleState().name());
        o.put("validFromMs", f.temporal().validFromMs());
        if (f.temporal().validUntilMs() != null) {
            o.put("validUntilMs", f.temporal().validUntilMs());
        }
        o.put("recordedAtMs", f.temporal().recordedAtMs());
        if (f.temporal().invalidatedAtMs() != null) {
            o.put("invalidatedAtMs", f.temporal().invalidatedAtMs());
        }
        if (f.embeddingModelId() != null) {
            o.put("embeddingModelId", f.embeddingModelId());
        }
        o.put("embeddingDimensions", f.embeddingDimensions());
        o.put("createdAtMs", f.createdAtMs());
        o.put("updatedAtMs", f.updatedAtMs());
        return o.toString();
    }

    @Nullable
    private MemoryFact decodeFactPayload(
            @NonNull String payloadJson,
            @NonNull Map<String, StoredVector> savedVectors) throws JSONException {
        if (payloadJson.isBlank()) {
            return null;
        }
        JSONObject o = new JSONObject(payloadJson);
        String id = o.optString("id", "");
        if (id.isBlank()) {
            return null;
        }
        long now = clock.nowMs();
        long createdAt = o.optLong("createdAtMs", now);
        long updatedAt = o.optLong("updatedAtMs", createdAt);
        long lastAccessed = o.optLong("lastAccessedAtMs", updatedAt);
        MemoryStatus status = parseStatusOr(o.optString("status", MemoryStatus.ACTIVE.name()), MemoryStatus.ACTIVE);
        FactLifecycleState lifecycleState = parseLifecycleOr(
                o.optString("lifecycleState", ""), FactLifecycleState.fromMemoryStatus(status));
        long validFrom = o.optLong("validFromMs", createdAt);
        Long validUntil = o.has("validUntilMs") && !o.isNull("validUntilMs") ? o.optLong("validUntilMs") : null;
        long recordedAt = o.optLong("recordedAtMs", createdAt);
        Long invalidatedAt = o.has("invalidatedAtMs") && !o.isNull("invalidatedAtMs")
                ? o.optLong("invalidatedAtMs") : null;
        String sourceEp = o.has("sourceEpisodeId") && !o.isNull("sourceEpisodeId")
                ? o.optString("sourceEpisodeId", null) : null;
        String supersededBy = o.has("supersededById") && !o.isNull("supersededById")
                ? o.optString("supersededById", null) : null;
        StoredVector storedVec = savedVectors.get(id);
        float[] vec = storedVec != null ? storedVec.vector() : null;
        String modelId = o.has("embeddingModelId") && !o.isNull("embeddingModelId")
                ? o.optString("embeddingModelId", null) : null;
        if ((modelId == null || modelId.isBlank()) && storedVec != null) {
            modelId = storedVec.modelId();
        }
        int dims = vec != null ? vec.length : o.optInt("embeddingDimensions", 0);
        return new MemoryFact(
                id,
                MemoryScope.parse(o.optString("scope", MemoryScope.GLOBAL.wireValue())),
                parseCategoryOr(o.optString("category", MemoryCategory.FACT.name()), MemoryCategory.FACT),
                o.optString("title", id),
                o.optString("content", ""),
                readJsonStringList(o.optJSONArray("tags")),
                readJsonStringList(o.optJSONArray("links")),
                o.optDouble("confidence", 0.8),
                o.optDouble("importance", 0.5),
                o.optInt("accessCount", 0),
                lastAccessed,
                sourceEp,
                supersededBy,
                vec,
                status,
                createdAt,
                updatedAt,
                o.optString("subject", ""),
                o.optString("predicate", ""),
                o.optString("objectValue", ""),
                o.optInt("evidenceCount", 1),
                new BiTemporalSpan(validFrom, validUntil, recordedAt, invalidatedAt),
                lifecycleState,
                modelId,
                dims,
                readJsonStringList(o.optJSONArray("sourceEpisodeIds")));
    }

    private static String encodeCorePayload(@NonNull CoreMemoryBlock block) throws JSONException {
        return new JSONObject()
                .put("key", block.key())
                .put("content", block.content())
                .put("maxChars", block.maxChars())
                .put("updatedAtMs", block.updatedAtMs())
                .toString();
    }

    @Nullable
    private static CoreMemoryBlock decodeCorePayload(@NonNull String payloadJson) throws JSONException {
        if (payloadJson.isBlank()) {
            return null;
        }
        JSONObject o = new JSONObject(payloadJson);
        String key = o.optString("key", "");
        if (key.isBlank()) {
            return null;
        }
        return new CoreMemoryBlock(
                key,
                o.optString("content", ""),
                o.optInt("maxChars", 1200),
                o.optLong("updatedAtMs", 0L));
    }

    private static String encodeEpisodePayload(@NonNull MemoryEpisode ep) throws JSONException {
        return new JSONObject()
                .put("id", ep.id())
                .put("sessionId", ep.sessionId())
                .put("agentId", ep.agentId())
                .put("modality", ep.modality().name())
                .put("role", ep.role())
                .put("content", ep.content())
                .put("importance", ep.importance())
                .put("consolidated", ep.consolidated())
                .put("createdAtMs", ep.createdAtMs())
                .toString();
    }

    @Nullable
    private MemoryEpisode decodeEpisodePayload(@NonNull String payloadJson) throws JSONException {
        if (payloadJson.isBlank()) {
            return null;
        }
        JSONObject o = new JSONObject(payloadJson);
        String id = o.optString("id", "");
        if (id.isBlank()) {
            return null;
        }
        return new MemoryEpisode(
                id,
                o.optString("sessionId", ""),
                o.optString("agentId", ""),
                Modality.valueOf(o.optString("modality", Modality.TEXT.name())),
                o.optString("role", "user"),
                o.optString("content", ""),
                o.optDouble("importance", 0.5),
                o.optBoolean("consolidated", false) || consolidatedEpisodeIds.contains(id),
                o.optLong("createdAtMs", 0L));
    }

    private static String encodeRelationPayload(@NonNull KnowledgeRelation r) throws JSONException {
        return new JSONObject()
                .put("src", r.sourceEntity())
                .put("rel", r.relationType())
                .put("dst", r.targetEntity())
                .put("conf", r.confidence())
                .put("ts", r.updatedAtMs())
                .toString();
    }

    @Nullable
    private static KnowledgeRelation decodeRelationPayload(@NonNull String payloadJson) throws JSONException {
        if (payloadJson.isBlank()) {
            return null;
        }
        JSONObject o = new JSONObject(payloadJson);
        String src = o.optString("src", "");
        String rel = o.optString("rel", "");
        String dst = o.optString("dst", "");
        if (src.isBlank() || rel.isBlank() || dst.isBlank()) {
            return null;
        }
        return new KnowledgeRelation(src, rel, dst, o.optDouble("conf", 0.8), o.optLong("ts", 0L));
    }

    // ---- Incremental Binary Vector Store (vectors.bin) ----

    private void loadVectorBinaryStore() {
        vectorIndex.clear();
        vectorFileRecords = 0;
        if (!vectorsBinFile.exists() || !vectorsBinFile.isFile()) {
            return;
        }
        boolean needsRepair = false;
        try (DataInputStream dis = new DataInputStream(new BufferedInputStream(new FileInputStream(vectorsBinFile)))) {
            byte[] header = new byte[8];
            dis.readFully(header);
            ByteBuffer hb = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN);
            int magic = hb.getInt();
            int format = hb.getInt();
            if (magic != VECTOR_MAGIC || format != VECTOR_FORMAT) {
                logger.w(TAG, "Unrecognized vectors.bin header; resetting sidecar");
                vectorsBinFile.delete();
                return;
            }
            while (true) {
                int opByte = dis.read();
                if (opByte < 0) {
                    break;
                }
                int idLen = readLeInt(dis);
                if (idLen <= 0 || idLen > 64 * 1024) {
                    needsRepair = true;
                    break;
                }
                byte[] idBytes = new byte[idLen];
                dis.readFully(idBytes);
                String factId = new String(idBytes, StandardCharsets.UTF_8);

                int modelLen = readLeInt(dis);
                if (modelLen < 0 || modelLen > 64 * 1024) {
                    needsRepair = true;
                    break;
                }
                String modelId = null;
                if (modelLen > 0) {
                    byte[] modelBytes = new byte[modelLen];
                    dis.readFully(modelBytes);
                    modelId = new String(modelBytes, StandardCharsets.UTF_8);
                }

                int dim = readLeInt(dis);
                if (dim < 0 || dim > 16 * 1024) {
                    needsRepair = true;
                    break;
                }
                if (opByte == VECTOR_OP_PUT) {
                    byte[] floatBytes = new byte[dim * 4];
                    dis.readFully(floatBytes);
                    ByteBuffer fb = ByteBuffer.wrap(floatBytes).order(ByteOrder.LITTLE_ENDIAN);
                    float[] vec = new float[dim];
                    for (int i = 0; i < dim; i++) {
                        vec[i] = fb.getFloat();
                    }
                    if (dim > 0) {
                        vectorIndex.put(factId, new StoredVector(modelId, dim, vec));
                    }
                    vectorFileRecords++;
                } else if (opByte == VECTOR_OP_DELETE) {
                    vectorIndex.remove(factId);
                    vectorFileRecords++;
                } else {
                    needsRepair = true;
                    break;
                }
            }
        } catch (EOFException truncated) {
            logger.w(TAG, "Truncated trailing record in vectors.bin; compacting");
            needsRepair = true;
        } catch (IOException ex) {
            logger.e(TAG, "Failed to read vectors.bin", ex);
            needsRepair = true;
        }
        if (needsRepair) {
            compactVectorBinaryStore();
        }
    }

    private void updateVectorEntryIncremental(
            @NonNull String factId,
            @Nullable String modelId,
            @Nullable float[] nextVec,
            @Nullable MemoryFact previousFact) {
        StoredVector existing = vectorIndex.get(factId);
        if (nextVec == null || nextVec.length == 0) {
            if (existing != null) {
                vectorIndex.remove(factId);
                appendVectorDeleteRecord(factId);
            }
            return;
        }
        boolean unchanged = existing != null
                && Objects.equals(existing.modelId(), modelId)
                && existing.dimensions() == nextVec.length
                && Arrays.equals(existing.vector(), nextVec);
        if (unchanged && previousFact != null) {
            return;
        }
        float[] copy = nextVec.clone();
        vectorIndex.put(factId, new StoredVector(modelId, copy.length, copy));
        appendVectorPutRecord(factId, modelId, copy);
        if (shouldCompactVectorStore()) {
            compactVectorBinaryStore();
        }
    }

    private boolean shouldCompactVectorStore() {
        return vectorFileRecords > Math.max(VECTOR_COMPACT_MIN_RECORDS, vectorIndex.size() * VECTOR_COMPACT_RATIO);
    }

    private void appendVectorPutRecord(@NonNull String factId, @Nullable String modelId, @NonNull float[] vec) {
        byte[] record = encodeVectorRecord(VECTOR_OP_PUT, factId, modelId, vec);
        appendVectorRecordBytes(record);
    }

    private void appendVectorDeleteRecord(@NonNull String factId) {
        byte[] record = encodeVectorRecord(VECTOR_OP_DELETE, factId, null, null);
        appendVectorRecordBytes(record);
    }

    private void appendVectorRecordBytes(@NonNull byte[] recordBytes) {
        try {
            File parent = vectorsBinFile.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.exists()) {
                throw new IOException("Cannot create index dir: " + parent.getAbsolutePath());
            }
            boolean writeHeader = !vectorsBinFile.exists() || vectorsBinFile.length() == 0L;
            try (FileOutputStream fos = new FileOutputStream(vectorsBinFile, true)) {
                if (writeHeader) {
                    fos.write(encodeVectorHeader());
                }
                fos.write(recordBytes);
                fos.flush();
                fos.getFD().sync();
            }
            vectorFileRecords++;
        } catch (IOException ex) {
            logger.e(TAG, "Failed to append vector record to vectors.bin", ex);
        }
    }

    private void compactVectorBinaryStore() {
        try {
            File parent = vectorsBinFile.getParentFile();
            if (parent != null && !parent.exists() && !parent.mkdirs() && !parent.exists()) {
                throw new IOException("Cannot create index dir: " + parent.getAbsolutePath());
            }
            File tmp = new File(parent, vectorsBinFile.getName() + ".tmp." + System.nanoTime());
            int written = 0;
            try (FileOutputStream fos = new FileOutputStream(tmp)) {
                fos.write(encodeVectorHeader());
                for (Map.Entry<String, StoredVector> entry : vectorIndex.entrySet()) {
                    StoredVector sv = entry.getValue();
                    if (sv.vector().length == 0) {
                        continue;
                    }
                    fos.write(encodeVectorRecord(VECTOR_OP_PUT, entry.getKey(), sv.modelId(), sv.vector()));
                    written++;
                }
                fos.flush();
                fos.getFD().sync();
            }
            try {
                Files.move(tmp.toPath(), vectorsBinFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException atomicUnsupported) {
                Files.move(tmp.toPath(), vectorsBinFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
            vectorFileRecords = written;
        } catch (IOException ex) {
            logger.e(TAG, "Failed to compact vectors.bin", ex);
        }
    }

    private static byte[] encodeVectorHeader() {
        ByteBuffer hb = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN);
        hb.putInt(VECTOR_MAGIC);
        hb.putInt(VECTOR_FORMAT);
        return hb.array();
    }

    private static byte[] encodeVectorRecord(
            byte op,
            @NonNull String factId,
            @Nullable String modelId,
            @Nullable float[] vec) {
        byte[] idBytes = factId.getBytes(StandardCharsets.UTF_8);
        byte[] modelBytes = (modelId == null || modelId.isBlank())
                ? new byte[0]
                : modelId.getBytes(StandardCharsets.UTF_8);
        int dim = (op == VECTOR_OP_PUT && vec != null) ? vec.length : 0;
        int totalSize = 1 + 4 + idBytes.length + 4 + modelBytes.length + 4 + dim * 4;
        ByteBuffer buf = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN);
        buf.put(op);
        buf.putInt(idBytes.length);
        buf.put(idBytes);
        buf.putInt(modelBytes.length);
        if (modelBytes.length > 0) {
            buf.put(modelBytes);
        }
        buf.putInt(dim);
        if (dim > 0 && vec != null) {
            for (float v : vec) {
                buf.putFloat(v);
            }
        }
        return buf.array();
    }

    private static int readLeInt(@NonNull DataInputStream dis) throws IOException {
        byte[] b = new byte[4];
        dis.readFully(b);
        return ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN).getInt();
    }

    // ---- Cross-Process Vault Locking ----

    private void acquireVaultLock() {
        ReentrantLock jvmLock = IN_JVM_VAULT_LOCKS.computeIfAbsent(canonicalVaultKey, k -> new ReentrantLock());
        jvmLock.lock();
        if (lockDepth > 0) {
            lockDepth++;
            return;
        }
        try {
            File parent = vaultLockFile.getParentFile();
            if (parent != null && !parent.exists()) {
                parent.mkdirs();
            }
            if (parent != null && parent.exists()) {
                RandomAccessFile raf = new RandomAccessFile(vaultLockFile, "rw");
                try {
                    FileChannel channel = raf.getChannel();
                    activeFileLock = channel.lock();
                    activeLockRaf = raf;
                } catch (OverlappingFileLockException ignored) {
                    // 同一 JVM 内多类加载器/重叠通道场景退回 JVM 级互斥锁
                    raf.close();
                } catch (IOException ex) {
                    raf.close();
                    logger.w(TAG, "FileLock unavailable; using in-JVM lock: " + ex.getMessage());
                }
            }
        } catch (IOException ex) {
            logger.w(TAG, "Failed to open vault lock file; using in-JVM lock: " + ex.getMessage());
        }
        lockDepth = 1;
    }

    private void releaseVaultLock() {
        ReentrantLock jvmLock = IN_JVM_VAULT_LOCKS.get(canonicalVaultKey);
        try {
            if (lockDepth > 1) {
                lockDepth--;
                return;
            }
            lockDepth = 0;
            if (activeFileLock != null) {
                try {
                    activeFileLock.release();
                } catch (IOException ignored) {
                }
                activeFileLock = null;
            }
            if (activeLockRaf != null) {
                try {
                    activeLockRaf.close();
                } catch (IOException ignored) {
                }
                activeLockRaf = null;
            }
        } finally {
            if (jvmLock != null && jvmLock.isHeldByCurrentThread()) {
                jvmLock.unlock();
            }
        }
    }

    @NonNull
    private static String resolveCanonicalKey(@NonNull File dir) {
        try {
            return dir.getCanonicalPath();
        } catch (IOException ex) {
            return dir.getAbsolutePath();
        }
    }

    // ---- Markdown / JSON Helpers ----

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
            obj.put("format", 1);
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

    private void loadRelations() {
        try {
            String raw = AtomicFileCodec.readUtf8OrNull(relationsFile);
            if (raw != null && !raw.isBlank()) {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject o = arr.getJSONObject(i);
                    Long invalidatedAt = o.has("invalidatedAtMs") && !o.isNull("invalidatedAtMs")
                            ? o.optLong("invalidatedAtMs")
                            : null;
                    graph.upsertRelationEntry(new KnowledgeRelation(
                            o.getString("src"), o.getString("rel"), o.getString("dst"),
                            o.optDouble("conf", 0.8), o.optLong("ts", 0L)), invalidatedAt);
                }
            }
        } catch (IOException | JSONException ex) {
            logger.e(TAG, "Failed to load relations", ex);
        }
    }

    private void saveRelations() {
        try {
            JSONArray arr = new JSONArray();
            for (BacklinkGraph.RelationEntry entry : graph.allRelationEntries()) {
                KnowledgeRelation r = entry.relation();
                JSONObject o = new JSONObject();
                o.put("src", r.sourceEntity());
                o.put("rel", r.relationType());
                o.put("dst", r.targetEntity());
                o.put("conf", r.confidence());
                o.put("ts", r.updatedAtMs());
                if (entry.invalidatedAtMs() != null) {
                    o.put("invalidatedAtMs", entry.invalidatedAtMs());
                }
                arr.put(o);
            }
            AtomicFileCodec.writeUtf8Atomic(relationsFile, arr.toString());
        } catch (IOException | JSONException ex) {
            logger.e(TAG, "Failed to save relations", ex);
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

    @NonNull
    static String escapeEpisodeContent(@NonNull String raw) {
        String s = raw.replace("\\", "\\\\")
                .replace("\r", "\\r")
                .replace("\n", "\\n")
                .replace("-->", "--\\>")
                .replace("<!--", "<\\!--")
                .replace("] ", "\\] ");
        return s;
    }

    @NonNull
    static String unescapeEpisodeContent(@NonNull String escaped) {
        StringBuilder sb = new StringBuilder(escaped.length());
        for (int i = 0; i < escaped.length(); i++) {
            char c = escaped.charAt(i);
            if (c == '\\' && i + 1 < escaped.length()) {
                char next = escaped.charAt(i + 1);
                if (next == '\\') {
                    sb.append('\\');
                    i++;
                } else if (next == 'r') {
                    sb.append('\r');
                    i++;
                } else if (next == 'n') {
                    sb.append('\n');
                    i++;
                } else if (next == '>') {
                    sb.append('>');
                    i++;
                } else if (next == '!') {
                    sb.append('!');
                    i++;
                } else if (next == ']') {
                    sb.append(']');
                    i++;
                } else {
                    sb.append(c);
                }
            } else {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    @NonNull
    private static String sanitizeBracketHeader(@NonNull String raw) {
        return raw.replace("[", "").replace("]", "").replace("\r", "").replace("\n", "").trim();
    }

    private static List<String> readJsonStringList(@Nullable JSONArray arr) {
        if (arr == null || arr.length() == 0) {
            return List.of();
        }
        List<String> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            String s = arr.optString(i, "").trim();
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
        return List.copyOf(out);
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
            return Integer.toHexString(text.hashCode());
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
