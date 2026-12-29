package com.yovo.biz_agent.internal.port;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.memory.CoreMemoryBlock;
import com.yovo.biz_agent.model.memory.KnowledgeRelation;
import com.yovo.biz_agent.model.memory.MemoryBackendMode;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.memory.MemoryFact;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryQuery;
import com.yovo.biz_agent.model.memory.MemoryScope;

import java.util.List;

/**
 * 双记忆引擎统一持久化与检索契约：
 * 模式 A（DocumentVaultMemoryEngine）与模式 B（SqliteHybridMemoryEngine）必须完全等价实现本契约。
 */
public interface MemoryStore {

    @NonNull
    MemoryBackendMode backendMode();

    // ---- Tier 4: Procedural Rules ----
    @NonNull
    String loadRules();

    void saveRules(@NonNull String rulesMarkdown);

    // ---- Tier 3: Core Memory Blocks ----
    @NonNull
    List<CoreMemoryBlock> listCoreBlocks();

    @Nullable
    CoreMemoryBlock loadCoreBlock(@NonNull String key);

    void saveCoreBlock(@NonNull CoreMemoryBlock block);

    // ---- Tier 2: Episodic Timeline ----
    void appendEpisode(@NonNull MemoryEpisode episode);

    @NonNull
    List<MemoryEpisode> listUnconsolidatedEpisodes(int limit);

    void markEpisodesConsolidated(@NonNull List<String> episodeIds);

    @NonNull
    List<MemoryEpisode> listAllEpisodes(int limit);

    // ---- Tier 3: Semantic Facts ----
    void upsertFact(@NonNull MemoryFact fact);

    @Nullable
    MemoryFact loadFact(@NonNull String factId);

    @NonNull
    List<MemoryFact> listActiveFacts(@Nullable MemoryScope scopeFilter);

    void markFactSuperseded(@NonNull String priorFactId, @NonNull String replacementFactId, long nowMs);

    void deleteFact(@NonNull String factId);

    void recordFactAccess(@NonNull String factId, long accessedAtMs);

    // ---- Tier 3: Knowledge Graph ----
    void upsertRelation(@NonNull KnowledgeRelation relation);

    void invalidateRelation(
            @NonNull String subject,
            @NonNull String predicate,
            @NonNull String objectValue,
            long invalidatedAtMs);

    @NonNull
    List<KnowledgeRelation> findNeighbors(@NonNull String entityName);

    @NonNull
    List<KnowledgeRelation> listAllRelations();

    // ---- Retrieval (Lexical + Vector + Graph candidates for RRF) ----
    @NonNull
    List<MemoryHit> searchLexical(@NonNull MemoryQuery query, int limit);

    @NonNull
    List<MemoryHit> searchVector(@NonNull MemoryQuery query, int limit);

    @NonNull
    List<MemoryHit> searchGraph(@NonNull MemoryQuery query, int limit);

    // ---- Maintenance & Integrity ----
    void compact(long nowMs);

    void clearAll();
}
