package com.yovo.biz_agent.internal.kernel.memory;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.model.memory.BiTemporalSpan;
import com.yovo.biz_agent.model.memory.FactLifecycleState;
import com.yovo.biz_agent.model.memory.KnowledgeRelation;
import com.yovo.biz_agent.model.memory.MemoryCategory;
import com.yovo.biz_agent.model.memory.MemoryFact;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryQuery;
import com.yovo.biz_agent.model.memory.MemoryScope;
import com.yovo.biz_agent.model.memory.MemoryStatus;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

public final class BiTemporalConflictResolverTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void sameSlotConflictSupersedesNonDestructivelyAndSupportsAsOfTimeTravel() throws Exception {
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        File root = tempFolder.newFolder("vault_bitemporal");
        DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(root, clock::get, AgentLogger.SILENT);
        BiTemporalConflictResolver resolver = new BiTemporalConflictResolver(vault, clock::get);
        HybridMemoryRetriever retriever = new HybridMemoryRetriever(clock::get);

        long t1 = clock.get();
        MemoryFact beijing = candidateTriple(
                "fact_city_1", MemoryScope.GLOBAL, MemoryCategory.PROFILE,
                "User Location", "User lives in Beijing",
                "user", "lives_in", "Beijing",
                0.85, 0.85, List.of("location"), "ep_1", t1);
        BiTemporalConflictResolver.ResolutionResult res1 = resolver.resolveAndCommit(beijing);
        assertEquals(BiTemporalConflictResolver.ResolutionOutcome.ACTIVATED, res1.outcome());
        assertNotNull(res1.committedFact());
        assertEquals(FactLifecycleState.ACTIVE, res1.committedFact().lifecycleState());

        // Move forward in time: user relocates to Shanghai
        long t2 = t1 + 86_400_000L;
        clock.set(t2);
        MemoryFact shanghai = candidateTriple(
                "fact_city_2", MemoryScope.GLOBAL, MemoryCategory.PROFILE,
                "User Location", "User lives in Shanghai",
                "user", "lives_in", "Shanghai",
                0.92, 0.90, List.of("location"), "ep_2", t2);
        BiTemporalConflictResolver.ResolutionResult res2 = resolver.resolveAndCommit(shanghai);
        assertEquals(BiTemporalConflictResolver.ResolutionOutcome.SUPERSEDED_EXISTING, res2.outcome());
        assertEquals(List.of("fact_city_1"), res2.supersededFactIds());

        // Verify old fact was non-destructively superseded with exact bi-temporal bounds
        MemoryFact priorReloaded = vault.loadFact("fact_city_1");
        assertNotNull(priorReloaded);
        assertEquals(FactLifecycleState.SUPERSEDED, priorReloaded.lifecycleState());
        assertEquals(MemoryStatus.SUPERSEDED, priorReloaded.status());
        assertEquals("fact_city_2", priorReloaded.supersededById());
        assertEquals(Long.valueOf(t2), priorReloaded.temporal().validUntilMs());
        assertEquals(Long.valueOf(t2), priorReloaded.temporal().invalidatedAtMs());

        // Verify knowledge graph relation was invalidated in sync with superseded fact
        List<KnowledgeRelation> activeUserRelations = vault.findNeighbors("user");
        assertEquals(1, activeUserRelations.size());
        assertEquals("Shanghai", activeUserRelations.get(0).targetEntity());
        assertTrue(vault.findNeighbors("Beijing").isEmpty());

        // Default query (asOfTimestampMs == null) must ONLY recall current active fact (Shanghai)
        List<MemoryHit> currentHits = retriever.search(vault, new MemoryQuery(
                "lives_in Beijing Shanghai", null, Set.of(MemoryScope.GLOBAL), 5, false));
        assertEquals(1, currentHits.size());
        assertEquals("fact_city_2", currentHits.get(0).fact().id());
        assertEquals("Shanghai", currentHits.get(0).fact().objectValue());

        // Point-in-time historical query at t1 + 1000 must recall Beijing and NOT Shanghai
        List<MemoryHit> pastHits = retriever.search(vault, new MemoryQuery(
                "lives_in Beijing Shanghai", null, Set.of(MemoryScope.GLOBAL), 5, false, t1 + 1_000L));
        assertEquals(1, pastHits.size());
        assertEquals("fact_city_1", pastHits.get(0).fact().id());
        assertEquals("Beijing", pastHits.get(0).fact().objectValue());

        // Reload vault from Markdown files and verify bi-temporal time travel survives restart
        DocumentVaultMemoryEngine reopened = new DocumentVaultMemoryEngine(root, clock::get, AgentLogger.SILENT);
        List<MemoryHit> reopenedPastHits = retriever.search(reopened, new MemoryQuery(
                "lives_in Beijing", null, Set.of(MemoryScope.GLOBAL), 5, false, t1 + 5_000L));
        assertEquals(1, reopenedPastHits.size());
        assertEquals("fact_city_1", reopenedPastHits.get(0).fact().id());
    }

    @Test
    public void equivalentSlotMergesAndReinforcesConfidenceEvidenceTagsAndEpisodes() throws Exception {
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        File root = tempFolder.newFolder("vault_merge");
        DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(root, clock::get, AgentLogger.SILENT);
        BiTemporalConflictResolver resolver = new BiTemporalConflictResolver(vault, clock::get);

        MemoryFact first = candidateTriple(
                "fact_coffee_1", MemoryScope.GLOBAL, MemoryCategory.PREFERENCE,
                "Coffee Preference", "User prefers iced americano",
                "user", "prefers_drink", "Iced Americano",
                0.70, 0.75, List.of("drink"), "ep_10", clock.get());
        BiTemporalConflictResolver.ResolutionResult r1 = resolver.resolveAndCommit(first);
        assertEquals(BiTemporalConflictResolver.ResolutionOutcome.ACTIVATED, r1.outcome());

        clock.addAndGet(60_000L);
        MemoryFact duplicate = candidateTriple(
                "fact_coffee_2", MemoryScope.GLOBAL, MemoryCategory.PREFERENCE,
                "Coffee Preference", "User likes iced americano.",
                "user", "prefers_drink", "  iced americano. ",
                0.80, 0.85, List.of("morning", "drink"), "ep_11", clock.get());
        BiTemporalConflictResolver.ResolutionResult r2 = resolver.resolveAndCommit(duplicate);

        assertEquals(BiTemporalConflictResolver.ResolutionOutcome.MERGED_INTO_EXISTING, r2.outcome());
        assertNotNull(r2.committedFact());
        assertEquals("fact_coffee_1", r2.committedFact().id());
        assertEquals(2, r2.committedFact().evidenceCount());
        assertTrue("Confidence must increase on reinforcement", r2.committedFact().confidence() > 0.80);
        assertTrue(r2.committedFact().tags().contains("drink"));
        assertTrue(r2.committedFact().tags().contains("morning"));
        assertEquals(List.of("ep_10", "ep_11"), r2.committedFact().sourceEpisodeIds());
        assertEquals(1, vault.listActiveFacts(MemoryScope.GLOBAL).size());
    }

    @Test
    public void privacyRedactionNoiseRejectionAndTopicCascadeForgetWorkEndToEnd() throws Exception {
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        File root = tempFolder.newFolder("vault_privacy");
        DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(root, clock::get, AgentLogger.SILENT);
        BiTemporalConflictResolver resolver = new BiTemporalConflictResolver(vault, clock::get);
        HybridMemoryRetriever retriever = new HybridMemoryRetriever(clock::get);

        // 1. Low-confidence noise is REJECTED
        MemoryFact lowConf = candidateTriple(
                "fact_noise", MemoryScope.GLOBAL, MemoryCategory.FACT,
                "Noise", "Maybe likes rain",
                "user", "likes_weather", "rain",
                0.20, 0.30, List.of(), "ep_n", clock.get());
        assertEquals(BiTemporalConflictResolver.ResolutionOutcome.REJECTED,
                resolver.resolveAndCommit(lowConf).outcome());

        // 2. Password / secret predicate is REJECTED
        MemoryFact secretFact = candidateTriple(
                "fact_pwd", MemoryScope.GLOBAL, MemoryCategory.FACT,
                "Password", "我的银行密码是 88886666",
                "user", "password", "88886666",
                0.95, 0.90, List.of(), "ep_p", clock.get());
        assertEquals(BiTemporalConflictResolver.ResolutionOutcome.REJECTED,
                resolver.resolveAndCommit(secretFact).outcome());

        // 3. Incidental API key inside a legitimate procedural fact is REDACTED before persistence
        MemoryFact withApiKey = candidateTriple(
                "fact_proc_1", MemoryScope.GLOBAL, MemoryCategory.PROCEDURAL,
                "Code Review Rule",
                "Always review scripts using key sk-proj-1234567890abcdef123456 before pushing",
                "user", "procedural_code_review", "Review scripts before pushing",
                0.90, 0.88, List.of("procedural", "project_apollo"), "ep_a", clock.get());
        BiTemporalConflictResolver.ResolutionResult redactedRes = resolver.resolveAndCommit(withApiKey);
        assertEquals(BiTemporalConflictResolver.ResolutionOutcome.ACTIVATED, redactedRes.outcome());
        assertNotNull(redactedRes.committedFact());
        assertFalse(redactedRes.committedFact().content().contains("1234567890abcdef"));
        assertTrue(redactedRes.committedFact().content().contains("sk-***REDACTED***"));
        File mdFile = new File(new File(vault.vaultDir(), "topics"), "fact_proc_1.md");
        String diskContent = Files.readString(mdFile.toPath(), StandardCharsets.UTF_8);
        assertFalse("Secret must never hit disk in plaintext", diskContent.contains("1234567890abcdef"));

        // 4. Expire and reactivate lifecycle transition
        MemoryFact expired = resolver.expireFact("fact_proc_1");
        assertNotNull(expired);
        assertEquals(FactLifecycleState.EXPIRED, expired.lifecycleState());
        assertTrue(vault.listActiveFacts(MemoryScope.GLOBAL).isEmpty());
        MemoryFact reactivated = resolver.reactivateFact("fact_proc_1");
        assertNotNull(reactivated);
        assertEquals(FactLifecycleState.ACTIVE, reactivated.lifecycleState());

        // 5. Cascade forgetByTopic removes active AND superseded historical facts + KG edges
        long t1 = clock.get();
        resolver.resolveAndCommit(candidateTriple(
                "fact_apollo_1", MemoryScope.GLOBAL, MemoryCategory.EVENT,
                "Project Apollo", "Apollo phase 1 milestone",
                "user", "apollo_phase", "Phase 1",
                0.88, 0.85, List.of("project_apollo"), "ep_ap1", t1));
        clock.addAndGet(10_000L);
        resolver.resolveAndCommit(candidateTriple(
                "fact_apollo_2", MemoryScope.GLOBAL, MemoryCategory.EVENT,
                "Project Apollo", "Apollo phase 2 milestone",
                "user", "apollo_phase", "Phase 2",
                0.90, 0.88, List.of("project_apollo"), "ep_ap2", clock.get()));
        resolver.resolveAndCommit(candidateTriple(
                "fact_keep", MemoryScope.GLOBAL, MemoryCategory.PREFERENCE,
                "Music Taste", "User likes jazz music",
                "user", "prefers_music", "Jazz",
                0.88, 0.80, List.of("music"), "ep_m", clock.get()));

        BiTemporalConflictResolver.ForgetReport report = resolver.forgetByTopic("apollo");
        assertEquals(3, report.forgottenFactCount());
        assertTrue(report.removedRelationCount() >= 1);
        assertNull(vault.loadFact("fact_apollo_1"));
        assertNull(vault.loadFact("fact_apollo_2"));
        assertNull(vault.loadFact("fact_proc_1"));
        assertNotNull(vault.loadFact("fact_keep"));

        // Forgotten historical facts must not appear even under asOfTimestampMs time travel
        List<MemoryHit> historicalApollo = retriever.search(vault, new MemoryQuery(
                "Apollo phase", null, Set.of(MemoryScope.GLOBAL), 5, false, t1 + 1_000L));
        assertTrue(historicalApollo.isEmpty());
    }

    @Test
    public void ruleBasedExtractorProducesNonNegativePredicateHashes() {
        long ts = 1_700_000_000_000L;
        com.yovo.biz_agent.model.memory.MemoryEpisode procEp = new com.yovo.biz_agent.model.memory.MemoryEpisode(
                "ep_hash_1", "sess_h", "agent.chat",
                com.yovo.biz_agent.model.agent.Modality.TEXT, "user",
                "以后总是使用简洁列表格式整理会议纪要要点", 0.9, false, ts);
        com.yovo.biz_agent.model.memory.MemoryEpisode prefEp = new com.yovo.biz_agent.model.memory.MemoryEpisode(
                "ep_hash_2", "sess_h", "agent.chat",
                com.yovo.biz_agent.model.agent.Modality.TEXT, "user",
                "我喜欢周末去公园慢跑锻炼身体", 0.8, false, ts + 1_000L);
        RuleBasedMemoryExtractor.ExtractionBatch batch =
                RuleBasedMemoryExtractor.extract(List.of(procEp, prefEp), ts + 2_000L);
        assertEquals(2, batch.candidateFacts().size());
        for (MemoryFact f : batch.candidateFacts()) {
            assertFalse("Predicate hash must never contain a negative sign: " + f.predicate(),
                    f.predicate().contains("-"));
        }
    }

    private static MemoryFact candidateTriple(
            String id,
            MemoryScope scope,
            MemoryCategory category,
            String title,
            String content,
            String subject,
            String predicate,
            String objectValue,
            double confidence,
            double importance,
            List<String> tags,
            String episodeId,
            long ts) {
        return new MemoryFact(
                id, scope, category, title, content, tags, List.of(),
                confidence, importance, 0, ts, episodeId, null, null,
                MemoryStatus.ACTIVE, ts, ts,
                subject, predicate, objectValue, 1,
                BiTemporalSpan.activeFrom(ts, ts),
                FactLifecycleState.CANDIDATE,
                null, 0, List.of(episodeId));
    }
}
