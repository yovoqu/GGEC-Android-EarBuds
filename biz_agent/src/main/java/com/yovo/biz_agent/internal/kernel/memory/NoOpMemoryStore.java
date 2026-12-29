package com.yovo.biz_agent.internal.kernel.memory;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.MemoryStore;
import com.yovo.biz_agent.model.memory.CoreMemoryBlock;
import com.yovo.biz_agent.model.memory.KnowledgeRelation;
import com.yovo.biz_agent.model.memory.MemoryBackendMode;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.memory.MemoryFact;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryQuery;
import com.yovo.biz_agent.model.memory.MemoryScope;

import java.util.List;

/** 无痕模式零 IO 空记忆后端。 */
public final class NoOpMemoryStore implements MemoryStore {

    @NonNull
    @Override
    public MemoryBackendMode backendMode() {
        return MemoryBackendMode.DISABLED;
    }

    @NonNull
    @Override
    public String loadRules() {
        return "";
    }

    @Override
    public void saveRules(@NonNull String rulesMarkdown) {
    }

    @NonNull
    @Override
    public List<CoreMemoryBlock> listCoreBlocks() {
        return List.of();
    }

    @Nullable
    @Override
    public CoreMemoryBlock loadCoreBlock(@NonNull String key) {
        return null;
    }

    @Override
    public void saveCoreBlock(@NonNull CoreMemoryBlock block) {
    }

    @Override
    public void appendEpisode(@NonNull MemoryEpisode episode) {
    }

    @NonNull
    @Override
    public List<MemoryEpisode> listUnconsolidatedEpisodes(int limit) {
        return List.of();
    }

    @Override
    public void markEpisodesConsolidated(@NonNull List<String> episodeIds) {
    }

    @NonNull
    @Override
    public List<MemoryEpisode> listAllEpisodes(int limit) {
        return List.of();
    }

    @Override
    public void upsertFact(@NonNull MemoryFact fact) {
    }

    @Nullable
    @Override
    public MemoryFact loadFact(@NonNull String factId) {
        return null;
    }

    @NonNull
    @Override
    public List<MemoryFact> listActiveFacts(@Nullable MemoryScope scopeFilter) {
        return List.of();
    }

    @Override
    public void markFactSuperseded(@NonNull String priorFactId, @NonNull String replacementFactId, long nowMs) {
    }

    @Override
    public void deleteFact(@NonNull String factId) {
    }

    @Override
    public void recordFactAccess(@NonNull String factId, long accessedAtMs) {
    }

    @Override
    public void upsertRelation(@NonNull KnowledgeRelation relation) {
    }

    @Override
    public void invalidateRelation(
            @NonNull String subject,
            @NonNull String predicate,
            @NonNull String objectValue,
            long invalidatedAtMs) {
    }

    @NonNull
    @Override
    public List<KnowledgeRelation> findNeighbors(@NonNull String entityName) {
        return List.of();
    }

    @NonNull
    @Override
    public List<KnowledgeRelation> listAllRelations() {
        return List.of();
    }

    @NonNull
    @Override
    public List<MemoryHit> searchLexical(@NonNull MemoryQuery query, int limit) {
        return List.of();
    }

    @NonNull
    @Override
    public List<MemoryHit> searchVector(@NonNull MemoryQuery query, int limit) {
        return List.of();
    }

    @NonNull
    @Override
    public List<MemoryHit> searchGraph(@NonNull MemoryQuery query, int limit) {
        return List.of();
    }

    @Override
    public void compact(long nowMs) {
    }

    @Override
    public void clearAll() {
    }
}
