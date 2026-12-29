package com.yovo.biz_agent.internal.kernel.memory;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.MemoryStore;
import com.yovo.biz_agent.model.agent.Modality;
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

import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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

    @Test
    public void walReplayIsIdempotentAcrossAllMutationOperations() throws Exception {
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        File root = tempFolder.newFolder("vault_wal_replay");
        DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(root, clock::get, AgentLogger.SILENT);

        MemoryFact existingFact = new MemoryFact(
                "fact_del", MemoryScope.GLOBAL, MemoryCategory.FACT,
                "TempNote", "Temporary note linking [[TargetNode]]",
                List.of(), List.of("TargetNode"),
                0.8, 0.5, 0, clock.get(), null, null,
                null, MemoryStatus.ACTIVE, clock.get(), clock.get());
        vault.upsertFact(existingFact);
        vault.appendEpisode(new MemoryEpisode(
                "ep_dup", "sess_1", "agent.chat", Modality.TEXT,
                "user", "Already committed episode", 0.6, false, clock.get()));
        vault.upsertRelation(new KnowledgeRelation("user", "LIVES_IN", "Beijing", 0.9, clock.get()));

        // Inject uncommitted WAL records simulating a crash right before COMMIT
        File indexDir = new File(vault.vaultDir(), ".index");
        VaultWal wal = new VaultWal(indexDir, AgentLogger.SILENT);
        String upsertFactJson = new JSONObject()
                .put("id", "fact_replayed")
                .put("scope", MemoryScope.GLOBAL.wireValue())
                .put("category", MemoryCategory.FACT.name())
                .put("title", "Replayed Fact")
                .put("content", "Recovered cleanly from WAL")
                .put("confidence", 0.9)
                .put("importance", 0.8)
                .put("status", MemoryStatus.ACTIVE.name())
                .put("lifecycleState", "ACTIVE")
                .put("validFromMs", clock.get())
                .put("recordedAtMs", clock.get())
                .put("createdAtMs", clock.get())
                .put("updatedAtMs", clock.get())
                .toString();
        wal.begin(VaultWal.OP_UPSERT_FACT, "fact_replayed", upsertFactJson);
        wal.begin(VaultWal.OP_DELETE_FACT, "fact_del", new JSONObject().put("id", "fact_del").toString());
        wal.begin(VaultWal.OP_APPEND_EPISODE, "ep_dup", new JSONObject()
                .put("id", "ep_dup").put("sessionId", "sess_1").put("agentId", "agent.chat")
                .put("modality", Modality.TEXT.name()).put("role", "user")
                .put("content", "Already committed episode").put("importance", 0.6)
                .put("consolidated", false).put("createdAtMs", clock.get()).toString());
        wal.begin(VaultWal.OP_APPEND_EPISODE, "ep_recovered", new JSONObject()
                .put("id", "ep_recovered").put("sessionId", "sess_1").put("agentId", "agent.chat")
                .put("modality", Modality.TEXT.name()).put("role", "user")
                .put("content", "Recovered episode").put("importance", 0.7)
                .put("consolidated", false).put("createdAtMs", clock.get() + 1000L).toString());
        wal.begin(VaultWal.OP_UPSERT_CORE, "USER", new JSONObject()
                .put("key", "USER").put("content", "Recovered profile")
                .put("maxChars", 1000).put("updatedAtMs", clock.get()).toString());
        wal.begin(VaultWal.OP_INVALIDATE_RELATION, "user", new JSONObject()
                .put("src", "user").put("rel", "LIVES_IN").put("dst", "Beijing")
                .put("invalidatedAtMs", clock.get() + 2000L).toString());
        wal.begin(VaultWal.OP_UPSERT_RELATION, "user", new JSONObject()
                .put("src", "user").put("rel", "LIVES_IN").put("dst", "Shanghai")
                .put("conf", 0.95).put("ts", clock.get() + 2000L).toString());

        DocumentVaultMemoryEngine reopened = new DocumentVaultMemoryEngine(root, clock::get, AgentLogger.SILENT);
        assertNotNull(reopened.loadFact("fact_replayed"));
        assertNull(reopened.loadFact("fact_del"));
        assertNotNull(reopened.loadCoreBlock("USER"));
        assertEquals("Recovered profile", reopened.loadCoreBlock("USER").content());

        List<MemoryEpisode> eps = reopened.listAllEpisodes(10);
        assertEquals("WAL replay must be idempotent for already-present episodes", 2, eps.size());
        List<KnowledgeRelation> rels = reopened.findNeighbors("user");
        assertEquals(1, rels.size());
        assertEquals("Shanghai", rels.get(0).targetEntity());
        assertTrue(wal.readUncommitted().isEmpty());
    }

    @Test
    public void binaryVectorsAndDeleteGraphCleanupAndBatchedAccessWorkCleanly() throws Exception {
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        File root = tempFolder.newFolder("vault_vectors_bin");
        DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(root, clock::get, AgentLogger.SILENT);

        MemoryFact f1 = new MemoryFact(
                "fact_vec_a", MemoryScope.GLOBAL, MemoryCategory.FACT,
                "NodeA", "NodeA references [[NodeB]]",
                List.of(), List.of("NodeB"),
                0.9, 0.8, 0, clock.get(), null, null,
                new float[]{1.0f, 0.5f, -0.25f}, MemoryStatus.ACTIVE, clock.get(), clock.get());
        MemoryFact f2 = new MemoryFact(
                "fact_vec_b", MemoryScope.GLOBAL, MemoryCategory.FACT,
                "NodeB", "NodeB references [[NodeA]]",
                List.of(), List.of("NodeA"),
                0.9, 0.8, 0, clock.get(), null, null,
                new float[]{0.0f, 1.0f, 0.0f}, MemoryStatus.ACTIVE, clock.get(), clock.get());
        vault.upsertFact(f1);
        vault.upsertFact(f2);

        File vectorsBin = new File(new File(vault.vaultDir(), ".index"), "vectors.bin");
        File jsonSidecar = new File(new File(vault.vaultDir(), ".index"), "vectors.json");
        assertTrue(vectorsBin.exists());
        assertFalse(jsonSidecar.exists());

        vault.recordFactAccess("fact_vec_b", clock.get() + 5_000L);
        vault.recordFactAccess("fact_vec_b", clock.get() + 6_000L);
        vault.deleteFact("fact_vec_a");
        vault.close();

        DocumentVaultMemoryEngine reloaded = new DocumentVaultMemoryEngine(root, clock::get, AgentLogger.SILENT);
        assertNull(reloaded.loadFact("fact_vec_a"));
        MemoryFact reloadedF2 = reloaded.loadFact("fact_vec_b");
        assertNotNull(reloadedF2);
        assertArrayEquals(new float[]{0.0f, 1.0f, 0.0f}, reloadedF2.embeddingCopy(), 1e-6f);
        assertEquals(2, reloadedF2.accessCount());
        assertTrue("Deleting NodeA must clear incoming/outgoing graph links",
                reloaded.searchGraph(new MemoryQuery("NodeB", null, Set.of(MemoryScope.GLOBAL), 5, true), 5).isEmpty());
    }

    @Test
    public void overTwoHundredEpisodesPerDayDoNotHideUnconsolidatedAndEscapeSpecialTokens() throws Exception {
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        File root = tempFolder.newFolder("vault_many_eps");
        DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(root, clock::get, AgentLogger.SILENT);

        List<String> newestConsolidated = new ArrayList<>();
        for (int i = 0; i < 250; i++) {
            String id = "ep_" + i;
            String content = (i == 10)
                    ? "Line 1\nLine 2 ] with comment --> and <!-- markers"
                    : "Episode number " + i;
            vault.appendEpisode(new MemoryEpisode(
                    id, "sess_1", "agent.chat", Modality.TEXT,
                    "user", content, 0.5, false, clock.get() + i));
            if (i >= 30) {
                newestConsolidated.add(id);
            }
        }
        vault.markEpisodesConsolidated(newestConsolidated);

        List<MemoryEpisode> unconsolidated = vault.listUnconsolidatedEpisodes(50);
        assertEquals(30, unconsolidated.size());
        MemoryEpisode special = unconsolidated.stream()
                .filter(e -> "ep_10".equals(e.id()))
                .findFirst()
                .orElse(null);
        assertNotNull(special);
        assertEquals("Line 1\nLine 2 ] with comment --> and <!-- markers", special.content());
    }

    @Test
    public void migratorPaginatesBeyondFiveThousandAndPreservesConsolidatedState() {
        InMemoryEpisodeStore source = new InMemoryEpisodeStore();
        InMemoryEpisodeStore target = new InMemoryEpisodeStore();
        long base = 1_700_000_000_000L;
        for (int i = 0; i < 5_120; i++) {
            boolean consolidated = (i % 2 == 0);
            source.appendEpisode(new MemoryEpisode(
                    "ep_" + i, "sess_m", "agent.chat", Modality.TEXT,
                    "user", "Message " + i, 0.5, consolidated, base + i));
        }

        MemoryMigrator.MigrationReport report = MemoryMigrator.migrate(source, target, base + 10_000L);
        assertEquals(5_120, report.episodesCopied());
        assertEquals(5_120, target.episodes.size());
        assertEquals(2_560, target.consolidatedIds.size());
        assertEquals(2_560, target.listUnconsolidatedEpisodes(10_000).size());
    }

    private static final class InMemoryEpisodeStore implements MemoryStore {
        final Map<String, MemoryEpisode> episodes = new LinkedHashMap<>();
        final Set<String> consolidatedIds = new HashSet<>();

        @Override public MemoryBackendMode backendMode() { return MemoryBackendMode.DOCUMENT_VAULT; }
        @Override public String loadRules() { return ""; }
        @Override public void saveRules(String rulesMarkdown) {}
        @Override public List<CoreMemoryBlock> listCoreBlocks() { return List.of(); }
        @Override public CoreMemoryBlock loadCoreBlock(String key) { return null; }
        @Override public void saveCoreBlock(CoreMemoryBlock block) {}

        @Override
        public void appendEpisode(MemoryEpisode episode) {
            episodes.put(episode.id(), episode);
            if (episode.consolidated()) {
                consolidatedIds.add(episode.id());
            }
        }

        @Override
        public List<MemoryEpisode> listUnconsolidatedEpisodes(int limit) {
            List<MemoryEpisode> out = new ArrayList<>();
            for (MemoryEpisode ep : episodes.values()) {
                if (!consolidatedIds.contains(ep.id())) {
                    out.add(ep);
                    if (out.size() >= limit) {
                        break;
                    }
                }
            }
            return List.copyOf(out);
        }

        @Override
        public void markEpisodesConsolidated(List<String> episodeIds) {
            consolidatedIds.addAll(episodeIds);
        }

        @Override
        public List<MemoryEpisode> listAllEpisodes(int limit) {
            List<MemoryEpisode> out = new ArrayList<>(episodes.values());
            return out.size() > limit ? List.copyOf(out.subList(0, limit)) : List.copyOf(out);
        }

        @Override public void upsertFact(MemoryFact fact) {}
        @Override public MemoryFact loadFact(String factId) { return null; }
        @Override public List<MemoryFact> listActiveFacts(MemoryScope scopeFilter) { return List.of(); }
        @Override public void markFactSuperseded(String priorId, String replacementId, long nowMs) {}
        @Override public void deleteFact(String factId) {}
        @Override public void recordFactAccess(String factId, long accessedAtMs) {}
        @Override public void upsertRelation(KnowledgeRelation relation) {}
        @Override public void invalidateRelation(String subject, String predicate, String objectValue, long invalidatedAtMs) {}
        @Override public List<KnowledgeRelation> findNeighbors(String entityName) { return List.of(); }
        @Override public List<KnowledgeRelation> listAllRelations() { return List.of(); }
        @Override public List<MemoryHit> searchLexical(MemoryQuery query, int limit) { return List.of(); }
        @Override public List<MemoryHit> searchVector(MemoryQuery query, int limit) { return List.of(); }
        @Override public List<MemoryHit> searchGraph(MemoryQuery query, int limit) { return List.of(); }
        @Override public void compact(long nowMs) {}
        @Override public void clearAll() { episodes.clear(); consolidatedIds.clear(); }
    }
}
