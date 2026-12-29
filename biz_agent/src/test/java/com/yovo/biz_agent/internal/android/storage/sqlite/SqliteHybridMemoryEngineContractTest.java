package com.yovo.biz_agent.internal.android.storage.sqlite;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_agent.internal.kernel.memory.BacklinkGraph;
import com.yovo.biz_agent.internal.kernel.memory.BiTemporalConflictResolver;
import com.yovo.biz_agent.internal.kernel.memory.DocumentVaultMemoryEngine;
import com.yovo.biz_agent.internal.kernel.memory.HybridMemoryRetriever;
import com.yovo.biz_agent.internal.kernel.memory.SleepTimeConsolidator;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.model.agent.Modality;
import com.yovo.biz_agent.model.memory.BiTemporalSpan;
import com.yovo.biz_agent.model.memory.FactLifecycleState;
import com.yovo.biz_agent.model.memory.KnowledgeRelation;
import com.yovo.biz_agent.model.memory.MemoryCategory;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.memory.MemoryFact;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryQuery;
import com.yovo.biz_agent.model.memory.MemoryScope;
import com.yovo.biz_agent.model.memory.MemoryStatus;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

public final class SqliteHybridMemoryEngineContractTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void sqliteLexicalSqlPlanFiltersScopesBeforeLimitAndBindsTemporalBounds() {
        String fts = SqliteHybridMemoryEngine.sanitizeFtsQuery("语音助手 AND NOT project:alpha");
        assertFalse(fts.isEmpty());
        assertFalse(fts.toLowerCase().contains("\"and\""));
        assertFalse(fts.toLowerCase().contains("\"not\""));

        Set<MemoryScope> scopes = Set.of(MemoryScope.GLOBAL, MemoryScope.agentPrivate("agent.voice"));
        SqliteHybridMemoryEngine.LexicalSqlPlan activePlan =
                SqliteHybridMemoryEngine.buildLexicalSqlPlan(fts, scopes, null, 5);
        assertTrue("Scope filter must be in SQL WHERE before LIMIT",
                activePlan.sql().contains("AND f.scope IN (?,?)"));
        assertTrue(activePlan.sql().indexOf("f.scope IN") < activePlan.sql().indexOf("LIMIT ?"));
        assertTrue(Arrays.asList(activePlan.args()).contains(MemoryScope.GLOBAL.wireValue()));
        assertTrue(Arrays.asList(activePlan.args()).contains(MemoryScope.agentPrivate("agent.voice").wireValue()));

        SqliteHybridMemoryEngine.LexicalSqlPlan histPlan =
                SqliteHybridMemoryEngine.buildLexicalSqlPlan(fts, scopes, 1_700_000_050_000L, 5);
        assertTrue(histPlan.sql().contains("f.lifecycle_state != 'FORGOTTEN'"));
        assertTrue(histPlan.sql().contains("f.lifecycle_state != 'CANDIDATE'"));
        assertTrue(histPlan.sql().contains("f.valid_from <= ?"));
        assertTrue(histPlan.sql().contains("f.scope IN (?,?)"));
    }

    @Test
    public void sqliteFtsHygieneExcludesForgottenAndCandidateAndCollectsWikilinks() {
        long ts = 1_700_000_000_000L;
        MemoryFact active = fact("f_act", MemoryScope.GLOBAL, "Hub",
                "Linked to [[Audio_Pipeline]] and [[Latency_Target]]",
                List.of("Explicit_Link"), 0.9, FactLifecycleState.ACTIVE, MemoryStatus.ACTIVE, ts);
        MemoryFact forgotten = fact("f_for", MemoryScope.GLOBAL, "Forgotten",
                "Deleted secret", List.of(), 0.5, FactLifecycleState.FORGOTTEN, MemoryStatus.DELETED, ts);
        MemoryFact candidate = fact("f_cand", MemoryScope.GLOBAL, "Candidate",
                "Unverified draft", List.of(), 0.5, FactLifecycleState.CANDIDATE, MemoryStatus.ACTIVE, ts);

        assertTrue(SqliteHybridMemoryEngine.isFtsIndexable(active));
        assertFalse("FORGOTTEN facts must be excluded from FTS5", SqliteHybridMemoryEngine.isFtsIndexable(forgotten));
        assertFalse("CANDIDATE facts must be excluded from FTS5", SqliteHybridMemoryEngine.isFtsIndexable(candidate));

        List<String> allLinks = SqliteHybridMemoryEngine.collectAllLinks(active);
        assertEquals(List.of("Explicit_Link", "Audio_Pipeline", "Latency_Target"), allLinks);

        // Graph hit ranking must sort descending by score before RRF
        MemoryFact lowImp = fact("f_low", MemoryScope.GLOBAL, "Low", "Low", List.of(), 0.2,
                FactLifecycleState.ACTIVE, MemoryStatus.ACTIVE, ts);
        MemoryFact highImp = fact("f_high", MemoryScope.GLOBAL, "High", "High", List.of(), 0.95,
                FactLifecycleState.ACTIVE, MemoryStatus.ACTIVE, ts);
        MemoryFact midImp = fact("f_mid", MemoryScope.GLOBAL, "Mid", "Mid", List.of(), 0.6,
                FactLifecycleState.ACTIVE, MemoryStatus.ACTIVE, ts);
        List<MemoryHit> ranked = SqliteHybridMemoryEngine.rankAndLimitGraphHits(List.of(
                new MemoryHit(lowImp, 0.8 * lowImp.importance(), "sqlite_kg"),
                new MemoryHit(highImp, 0.8 * highImp.importance(), "sqlite_kg"),
                new MemoryHit(midImp, 0.8 * midImp.importance(), "sqlite_kg")), 2);
        assertEquals(2, ranked.size());
        assertEquals("f_high", ranked.get(0).fact().id());
        assertEquals("f_mid", ranked.get(1).fact().id());
    }

    @Test
    public void documentVaultParitySupportsBiTemporalGraphScopeFilteringSortedGraphAndRebuildClean() throws Exception {
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        File root = tempFolder.newFolder("vault_parity");
        DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(root, clock::get, AgentLogger.SILENT);

        long t1 = clock.get();
        // 1. Scope starvation regression: 30 facts in another scope + 2 facts in target scope
        MemoryScope otherScope = MemoryScope.agentPrivate("agent.other");
        MemoryScope targetScope = MemoryScope.agentPrivate("agent.target");
        for (int i = 0; i < 30; i++) {
            vault.upsertFact(fact("other_" + i, otherScope, "Noise " + i,
                    "benchmark query token alpha " + i, List.of(), 0.9,
                    FactLifecycleState.ACTIVE, MemoryStatus.ACTIVE, t1 + i));
        }
        vault.upsertFact(fact("target_1", targetScope, "Target Fact 1",
                "benchmark query token alpha target one", List.of(), 0.8,
                FactLifecycleState.ACTIVE, MemoryStatus.ACTIVE, t1 + 100));
        vault.upsertFact(fact("target_2", targetScope, "Target Fact 2",
                "benchmark query token alpha target two", List.of(), 0.7,
                FactLifecycleState.ACTIVE, MemoryStatus.ACTIVE, t1 + 101));

        List<MemoryHit> scopedHits = vault.searchLexical(
                new MemoryQuery("benchmark query token alpha", null, Set.of(targetScope), 5, false), 5);
        assertEquals("Scope filtering must not starve due to pre-filter LIMIT", 2, scopedHits.size());

        // 2. Bi-temporal graph: invalidated relation retained for historical asOf queries & persisted across restart
        vault.upsertRelation(new KnowledgeRelation("user", "LIVES_IN", "Beijing", 0.9, t1));
        long t2 = t1 + 10_000L;
        vault.invalidateRelation("user", "LIVES_IN", "Beijing", t2);
        vault.upsertRelation(new KnowledgeRelation("user", "LIVES_IN", "Shanghai", 0.95, t2));

        assertEquals(1, vault.findNeighbors("user").size());
        assertEquals("Shanghai", vault.findNeighbors("user").get(0).targetEntity());

        List<KnowledgeRelation> pastRels = vault.findNeighborsAsOf("user", t1 + 5_000L);
        assertEquals(1, pastRels.size());
        assertEquals("Beijing", pastRels.get(0).targetEntity());

        // Reload vault from disk & rebuildOrSyncFromMarkdownTruth() clears stale graph links cleanly
        DocumentVaultMemoryEngine reopened = new DocumentVaultMemoryEngine(root, clock::get, AgentLogger.SILENT);
        List<KnowledgeRelation> reopenedPast = reopened.findNeighborsAsOf("user", t1 + 5_000L);
        assertEquals(1, reopenedPast.size());
        assertEquals("Beijing", reopenedPast.get(0).targetEntity());

        // 3. Graph search sorts hits descending by importance before returning into RRF
        MemoryFact seed = fact("seed", MemoryScope.GLOBAL, "ProjectHub",
                "ProjectHub links [[LowNode]] and [[HighNode]]", List.of("LowNode", "HighNode"),
                0.8, FactLifecycleState.ACTIVE, MemoryStatus.ACTIVE, t2);
        MemoryFact lowNode = fact("low_node", MemoryScope.GLOBAL, "LowNode",
                "Background detail", List.of(), 0.2, FactLifecycleState.ACTIVE, MemoryStatus.ACTIVE, t2);
        MemoryFact highNode = fact("high_node", MemoryScope.GLOBAL, "HighNode",
                "Critical milestone", List.of(), 0.98, FactLifecycleState.ACTIVE, MemoryStatus.ACTIVE, t2);
        reopened.upsertFact(seed);
        reopened.upsertFact(lowNode);
        reopened.upsertFact(highNode);

        List<MemoryHit> graphHits = reopened.searchGraph(
                new MemoryQuery("ProjectHub", null, Set.of(MemoryScope.GLOBAL), 5, true), 5);
        assertEquals(2, graphHits.size());
        assertEquals("high_node", graphHits.get(0).fact().id());
        assertEquals("low_node", graphHits.get(1).fact().id());

        // Verify rebuildOrSyncFromMarkdownTruth clears stale document links after deleting topic file
        File seedFile = new File(new File(reopened.vaultDir(), "topics"), "seed.md");
        assertTrue(seedFile.delete());
        reopened.rebuildOrSyncFromMarkdownTruth();
        assertTrue("Stale graph links from removed markdown file must be cleared on rebuild",
                reopened.searchGraph(new MemoryQuery("LowNode", null, Set.of(MemoryScope.GLOBAL), 5, true), 5)
                        .isEmpty());
    }

    @Test
    public void historicalAsOfRecencyClampsFutureLastAccessedTimestamp() throws Exception {
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        File root = tempFolder.newFolder("vault_hist_recency");
        DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(root, clock::get, AgentLogger.SILENT);
        HybridMemoryRetriever retriever = new HybridMemoryRetriever(clock::get);

        long dayMs = 86_400_000L;
        long t0 = 1_700_000_000_000L;
        long tOlder = t0 - 30 * dayMs;
        long tNewer = t0 - 2 * dayMs;
        long asOf = t0;
        long futureAccess = t0 + 10 * dayMs;

        // Older fact was accessed later in the future; at asOf, newer fact must still have better recency
        MemoryFact olderFact = new MemoryFact(
                "f_old", MemoryScope.GLOBAL, MemoryCategory.FACT,
                "Audio Tuning", "Acoustic tuning profile alpha",
                List.of(), List.of(), 0.9, 0.8, 5, futureAccess,
                null, null, null, MemoryStatus.ACTIVE, tOlder, tOlder,
                "", "", "", 1, BiTemporalSpan.activeFrom(tOlder, tOlder),
                FactLifecycleState.ACTIVE, null, 0, List.of());
        MemoryFact newerFact = new MemoryFact(
                "f_new", MemoryScope.GLOBAL, MemoryCategory.FACT,
                "Audio Tuning", "Acoustic tuning profile alpha",
                List.of(), List.of(), 0.9, 0.8, 0, tNewer,
                null, null, null, MemoryStatus.ACTIVE, tNewer, tNewer,
                "", "", "", 1, BiTemporalSpan.activeFrom(tNewer, tNewer),
                FactLifecycleState.ACTIVE, null, 0, List.of());
        vault.upsertFact(olderFact);
        vault.upsertFact(newerFact);

        List<MemoryHit> histHits = retriever.search(vault,
                new MemoryQuery("Acoustic tuning profile alpha", null, Set.of(MemoryScope.GLOBAL), 5, false, asOf));
        assertEquals(2, histHits.size());
        assertEquals("Fact newer at asOf must outrank older fact with future lastAccessedAtMs",
                "f_new", histHits.get(0).fact().id());
    }

    @Test
    public void sleepTimeConsolidatorSchemaFallbackPrivacyRelationBlockingAndRetryIdempotency() throws Exception {
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        File root = tempFolder.newFolder("vault_consolidator_p0");
        DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(root, clock::get, AgentLogger.SILENT);
        BiTemporalConflictResolver resolver = new BiTemporalConflictResolver(vault, clock::get);

        assertTrue(SleepTimeConsolidator.EXTRACTION_JSON_SCHEMA_PROMPT.contains("\"facts\""));
        assertTrue(SleepTimeConsolidator.EXTRACTION_JSON_SCHEMA_PROMPT.contains("\"relations\""));
        assertTrue(SleepTimeConsolidator.EXTRACTION_JSON_SCHEMA_PROMPT.contains("\"coreUpdates\""));

        // 1. Schema mismatch gracefully degrades to RuleBasedMemoryExtractor instead of losing episodes
        vault.appendEpisode(new MemoryEpisode(
                "ep_schema_1", "sess_1", "agent.chat", Modality.TEXT,
                "user", "我搬到杭州了", 0.9, false, clock.get()));

        SleepTimeConsolidator.ConsolidationLlmInvoker badSchemaLlm = new SleepTimeConsolidator.ConsolidationLlmInvoker() {
            @Override
            public boolean isAvailable() {
                return true;
            }

            @Override
            public String extractJson(List<MemoryEpisode> episodes, String existingCoreContext) {
                return "{\"unexpected_key\": \"oops\"}";
            }
        };
        try (SleepTimeConsolidator consolidator = new SleepTimeConsolidator(
                vault, resolver, null, badSchemaLlm, clock::get, AgentLogger.SILENT)) {
            SleepTimeConsolidator.ConsolidationReport report = consolidator.consolidateSynchronously();
            assertTrue(report.succeeded());
            assertTrue("Schema mismatch must degrade to RuleBasedMemoryExtractor", report.usedFallbackExtractor());
            assertTrue(report.watermarkAdvanced());
            assertTrue(vault.listActiveFacts(MemoryScope.GLOBAL).stream()
                    .anyMatch(f -> "lives_in".equals(f.predicate()) && "杭州".equals(f.objectValue())));
        }

        // Verify persisted watermark survives consolidator restart
        long expectedWatermark = clock.get();
        try (SleepTimeConsolidator restarted = new SleepTimeConsolidator(
                vault, resolver, null, null, clock::get, AgentLogger.SILENT)) {
            assertEquals("Watermark must reload from MemoryStore",
                    expectedWatermark, restarted.lastWatermarkTimestampMs());
        }

        // 2. Network IOException during EXTRACTING also degrades gracefully to RuleBasedMemoryExtractor
        clock.addAndGet(5_000L);
        vault.appendEpisode(new MemoryEpisode(
                "ep_net_1", "sess_1", "agent.chat", Modality.TEXT,
                "user", "我叫小明", 0.9, false, clock.get()));
        SleepTimeConsolidator.ConsolidationLlmInvoker networkErrorLlm = new SleepTimeConsolidator.ConsolidationLlmInvoker() {
            @Override
            public boolean isAvailable() {
                return true;
            }

            @Override
            public String extractJson(List<MemoryEpisode> episodes, String existingCoreContext) throws Exception {
                throw new IOException("network unreachable");
            }
        };
        try (SleepTimeConsolidator consolidator = new SleepTimeConsolidator(
                vault, resolver, null, networkErrorLlm, clock::get, AgentLogger.SILENT)) {
            SleepTimeConsolidator.ConsolidationReport report = consolidator.consolidateSynchronously();
            assertTrue(report.succeeded());
            assertTrue(report.usedFallbackExtractor());
            assertTrue(vault.listActiveFacts(MemoryScope.GLOBAL).stream()
                    .anyMatch(f -> "name".equals(f.predicate()) && "小明".equals(f.objectValue())));
        }

        // 3. P0 Privacy Blacklist: rejected secret fact's relation MUST NOT leak into KG!
        clock.addAndGet(5_000L);
        vault.appendEpisode(new MemoryEpisode(
                "ep_secret_1", "sess_1", "agent.chat", Modality.TEXT,
                "user", "My password is secret_password_9999 and api key sk-proj-1234567890abcdef123456",
                0.9, false, clock.get()));
        SleepTimeConsolidator.ConsolidationLlmInvoker secretRelLlm = new SleepTimeConsolidator.ConsolidationLlmInvoker() {
            @Override
            public boolean isAvailable() {
                return true;
            }

            @Override
            public String extractJson(List<MemoryEpisode> episodes, String existingCoreContext) {
                return """
                        {
                          "facts": [
                            {
                              "subject": "user",
                              "predicate": "password",
                              "objectValue": "secret_password_9999",
                              "content": "password is secret_password_9999",
                              "kind": "SEMANTIC",
                              "confidence": 0.95
                            }
                          ],
                          "relations": [
                            {"from": "user", "relation": "PASSWORD", "to": "secret_password_9999"},
                            {"from": "user", "relation": "USES_KEY", "to": "sk-proj-1234567890abcdef123456"}
                          ],
                          "coreUpdates": {}
                        }
                        """;
            }
        };
        try (SleepTimeConsolidator consolidator = new SleepTimeConsolidator(
                vault, resolver, null, secretRelLlm, clock::get, AgentLogger.SILENT)) {
            SleepTimeConsolidator.ConsolidationReport report = consolidator.consolidateSynchronously();
            assertTrue(report.succeeded());
            assertEquals(0, report.factsCommitted());
            assertTrue("Both secret fact and secret relations must be rejected", report.factsRejected() >= 3);
            for (KnowledgeRelation rel : vault.listAllRelations()) {
                assertFalse("Secret relation must NEVER leak to KG: " + rel,
                        rel.targetEntity().contains("secret_password")
                                || rel.targetEntity().contains("1234567890abcdef")
                                || "PASSWORD".equalsIgnoreCase(rel.relationType()));
            }
        }

        // 4. Partial-commit retry idempotency: reinforcing same sourceEpisodeId must NOT inflate evidenceCount/confidence
        clock.addAndGet(5_000L);
        MemoryFact firstCommit = new MemoryFact(
                "fact_idem_1", MemoryScope.GLOBAL, MemoryCategory.PREFERENCE,
                "Tea Preference", "User drinks oolong tea",
                List.of("drink"), List.of(), 0.80, 0.80, 0, clock.get(),
                "ep_idem_1", null, null, MemoryStatus.ACTIVE, clock.get(), clock.get(),
                "user", "prefers_tea", "Oolong Tea", 1,
                BiTemporalSpan.activeFrom(clock.get(), clock.get()),
                FactLifecycleState.CANDIDATE, null, 0, List.of("ep_idem_1"));
        BiTemporalConflictResolver.ResolutionResult res1 = resolver.resolveAndCommit(firstCommit);
        assertEquals(BiTemporalConflictResolver.ResolutionOutcome.ACTIVATED, res1.outcome());
        double initialConf = res1.committedFact().confidence();

        // Simulate retry after yield-before-watermark with the exact same sourceEpisodeId
        MemoryFact retriedCommit = new MemoryFact(
                "fact_idem_2", MemoryScope.GLOBAL, MemoryCategory.PREFERENCE,
                "Tea Preference", "User drinks oolong tea",
                List.of("drink"), List.of(), 0.80, 0.80, 0, clock.get() + 1_000L,
                "ep_idem_1", null, null, MemoryStatus.ACTIVE, clock.get() + 1_000L, clock.get() + 1_000L,
                "user", "prefers_tea", "Oolong Tea", 1,
                BiTemporalSpan.activeFrom(clock.get(), clock.get() + 1_000L),
                FactLifecycleState.CANDIDATE, null, 0, List.of("ep_idem_1"));
        BiTemporalConflictResolver.ResolutionResult res2 = resolver.resolveAndCommit(retriedCommit);
        assertEquals(BiTemporalConflictResolver.ResolutionOutcome.MERGED_INTO_EXISTING, res2.outcome());
        assertEquals("Retrying same sourceEpisodeId must not increment evidenceCount",
                1, res2.committedFact().evidenceCount());
        assertEquals("Retrying same sourceEpisodeId must not inflate confidence",
                initialConf, res2.committedFact().confidence(), 1e-9);

        // Verify BacklinkGraph standalone bi-temporal invariant
        BacklinkGraph graph = new BacklinkGraph();
        graph.upsertRelation(new KnowledgeRelation("A", "LINKS", "B", 0.9, 100L));
        graph.invalidateRelation("A", "LINKS", "B", 200L);
        assertTrue(graph.oneHopNeighbors("A").isEmpty());
        assertTrue(graph.oneHopNeighbors("A", 150L).contains("b"));
        assertTrue(graph.oneHopNeighbors("A", 250L).isEmpty());
    }

    private static MemoryFact fact(
            String id,
            MemoryScope scope,
            String title,
            String content,
            List<String> links,
            double importance,
            FactLifecycleState lifecycleState,
            MemoryStatus status,
            long ts) {
        return new MemoryFact(
                id, scope, MemoryCategory.FACT, title, content,
                List.of(), links, 0.9, importance, 0, ts,
                null, null, null, status, ts, ts,
                "", "", "", 1, BiTemporalSpan.activeFrom(ts, ts),
                lifecycleState, null, 0, List.of());
    }
}
