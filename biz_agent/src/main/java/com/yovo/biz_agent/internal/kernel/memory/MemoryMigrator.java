package com.yovo.biz_agent.internal.kernel.memory;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.internal.port.MemoryStore;
import com.yovo.biz_agent.model.memory.CoreMemoryBlock;
import com.yovo.biz_agent.model.memory.KnowledgeRelation;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.memory.MemoryFact;

import java.util.List;
import java.util.Objects;

/**
 * 双记忆引擎双向无损迁移器（DOCUMENT_VAULT <-> SQLITE_HYBRID）：
 * 支持一键导出 SQLite 为可读 Markdown Vault，或把用户编辑后的 Vault 导入 SQLite。
 */
public final class MemoryMigrator {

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
        for (MemoryEpisode ep : source.listAllEpisodes(5_000)) {
            target.appendEpisode(ep);
            epCount++;
        }

        target.compact(nowMs);
        return new MigrationReport(rulesCopied, coreCount, factCount, relCount, epCount);
    }
}
