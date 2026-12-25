package com.yovo.biz_agent.internal.kernel.memory;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.model.memory.CoreMemoryBlock;
import com.yovo.biz_agent.model.memory.KnowledgeRelation;
import com.yovo.biz_agent.model.memory.MemoryCategory;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.memory.MemoryFact;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryQuery;
import com.yovo.biz_agent.model.memory.MemoryScope;
import com.yovo.biz_agent.model.memory.MemoryStatus;
import com.yovo.biz_agent.model.agent.Modality;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

public final class DocumentVaultMemoryEngineTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void markdownVaultSupportsBm25CjkBacklinksSelfHealingAndMigration() throws Exception {
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        File rootA = tempFolder.newFolder("vault_a");
        DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(rootA, clock::get, AgentLogger.SILENT);

        vault.saveRules("Do not interrupt during meetings.");
        assertEquals("Do not interrupt during meetings.", vault.loadRules());

        vault.saveCoreBlock(new CoreMemoryBlock("user_profile", "Name: Alice, prefers concise Chinese replies.", 500, clock.get()));
        assertNotNull(vault.loadCoreBlock("user_profile"));

        // Save facts with Chinese text, tags, and [[wikilinks]]
        MemoryFact projectFact = new MemoryFact(
                "fact_proj", MemoryScope.GLOBAL, MemoryCategory.FACT,
                "CES_2027_Project",
                "Alice is leading the [[Audio_Architecture]] design for CES 2027 语音助手项目.",
                List.of("work", "ces2027"), List.of("Audio_Architecture"),
                0.9, 0.9, 0, clock.get(), null, null,
                new float[]{1.0f, 0.0f, 0.0f}, MemoryStatus.ACTIVE, clock.get(), clock.get());
        MemoryFact neighborFact = new MemoryFact(
                "fact_arch", MemoryScope.GLOBAL, MemoryCategory.FACT,
                "Audio_Architecture",
                "Uses low-latency bidirectional streaming with local speech gating.",
                List.of("engineering"), List.of(),
                0.9, 0.85, 0, clock.get(), null, null,
                new float[]{0.8f, 0.2f, 0.0f}, MemoryStatus.ACTIVE, clock.get(), clock.get());

        vault.upsertFact(projectFact);
        vault.upsertFact(neighborFact);
        vault.upsertRelation(new KnowledgeRelation("Alice", "LEADS", "CES_2027_Project", 0.95, clock.get()));
        vault.appendEpisode(new MemoryEpisode(
                "ep_1", "sess_1", "agent.chat.general", Modality.TEXT,
                "user", "Remember CES 2027 语音助手", 0.7, false, clock.get()));

        // Verify Markdown files exist & MEMORY.md curated index generated
        File memoryMd = new File(vault.vaultDir(), "MEMORY.md");
        assertTrue(memoryMd.exists());
        String indexText = Files.readString(memoryMd.toPath(), StandardCharsets.UTF_8);
        assertTrue(indexText.contains("[[CES_2027_Project]]"));

        // Hybrid RRF search: CJK BM25 + Vector + Backlink 1-hop neighbor!
        HybridMemoryRetriever retriever = new HybridMemoryRetriever(clock::get);
        List<MemoryHit> hits = retriever.search(vault, new MemoryQuery(
                "语音助手项目", new float[]{1.0f, 0.0f, 0.0f}, Set.of(MemoryScope.GLOBAL), 5, true));
        assertFalse(hits.isEmpty());
        assertEquals("fact_proj", hits.get(0).fact().id());
        assertTrue("Expected 1-hop wikilink neighbor Audio_Architecture to be recalled",
                hits.stream().anyMatch(h -> "fact_arch".equals(h.fact().id())));

        // Delete derived .index/ and verify 100% self-healing from Markdown truth
        File indexDir = new File(vault.vaultDir(), ".index");
        for (File f : indexDir.listFiles()) {
            f.delete();
        }
        DocumentVaultMemoryEngine reloaded = new DocumentVaultMemoryEngine(rootA, clock::get, AgentLogger.SILENT);
        List<MemoryHit> afterHeal = retriever.search(reloaded, new MemoryQuery(
                "语音助手项目", null, Set.of(MemoryScope.GLOBAL), 5, true));
        assertFalse(afterHeal.isEmpty());
        assertEquals("fact_proj", afterHeal.get(0).fact().id());

        // Lossless migration to a second vault (same SPI used for Vault <-> SQLite)
        File rootB = tempFolder.newFolder("vault_b");
        DocumentVaultMemoryEngine target = new DocumentVaultMemoryEngine(rootB, clock::get, AgentLogger.SILENT);
        MemoryMigrator.MigrationReport report = MemoryMigrator.migrate(reloaded, target, clock.get());
        assertTrue(report.rulesCopied());
        assertEquals(1, report.coreBlocksCopied());
        assertEquals(2, report.factsCopied());
        assertEquals(1, report.episodesCopied());
        assertEquals("Do not interrupt during meetings.", target.loadRules());
    }
}
