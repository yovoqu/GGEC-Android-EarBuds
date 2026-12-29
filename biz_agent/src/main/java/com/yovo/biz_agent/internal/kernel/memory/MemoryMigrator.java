package com.yovo.biz_agent.internal.kernel.memory;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.internal.port.MemoryStore;
import com.yovo.biz_agent.model.memory.CoreMemoryBlock;
import com.yovo.biz_agent.model.memory.KnowledgeRelation;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.memory.MemoryFact;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 双记忆引擎双向无损迁移器（DOCUMENT_VAULT <-> SQLITE_HYBRID）：
 * 支持一键导出 SQLite 为可读 Markdown Vault，或把用户编辑后的 Vault 导入 SQLite。
 */
public final class MemoryMigrator {

    private static final int INITIAL_EPISODE_PAGE = 512;
    private static final int MAX_EPISODE_WINDOW = Integer.MAX_VALUE / 2;

    public record MigrationReport(
            boolean rulesCopied,
            int coreBlocksCopied,
            int factsCopied,
            int relationsCopied,
            int episodesCopied) {
    }

    private MemoryMigrator() {
    }

    @NonNull
    public static MigrationReport migrate(
            @NonNull MemoryStore source,
            @NonNull MemoryStore target,
            long nowMs) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(target, "target");

        String rules = source.loadRules();
        boolean rulesCopied = !rules.isBlank();
        if (rulesCopied) {
            target.saveRules(rules);
        }

        int coreCount = 0;
        for (CoreMemoryBlock block : source.listCoreBlocks()) {
            target.saveCoreBlock(block);
            coreCount++;
        }

        int factCount = 0;
        List<MemoryFact> factsToMigrate = source instanceof BiTemporalFactStore biStore
                ? biStore.listAllFacts(null)
                : source.listActiveFacts(null);
        for (MemoryFact fact : factsToMigrate) {
            target.upsertFact(fact);
            factCount++;
        }

        int relCount = 0;
        for (KnowledgeRelation rel : source.listAllRelations()) {
            target.upsertRelation(rel);
            relCount++;
        }

        int epCount = 0;
        Set<String> copiedIds = new HashSet<>();
        List<String> consolidatedIds = new ArrayList<>();
        int window = INITIAL_EPISODE_PAGE;
        while (true) {
            List<MemoryEpisode> batch = source.listAllEpisodes(window);
            for (MemoryEpisode ep : batch) {
                if (copiedIds.add(ep.id())) {
                    target.appendEpisode(ep);
                    epCount++;
                    if (ep.consolidated()) {
                        consolidatedIds.add(ep.id());
                    }
                }
            }
            if (batch.size() < window || window >= MAX_EPISODE_WINDOW) {
                break;
            }
            window = window > MAX_EPISODE_WINDOW / 2 ? MAX_EPISODE_WINDOW : window * 2;
        }
        if (!consolidatedIds.isEmpty()) {
            target.markEpisodesConsolidated(consolidatedIds);
        }

        target.compact(nowMs);
        return new MigrationReport(rulesCopied, coreCount, factCount, relCount, epCount);
    }
}
