package com.yovo.biz_agent.internal.kernel.memory;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.EmbeddingPort;
import com.yovo.biz_agent.model.agent.Modality;
import com.yovo.biz_agent.model.memory.MemoryCategory;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.memory.MemoryFact;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryQuery;
import com.yovo.biz_agent.model.memory.MemoryScope;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public final class AsyncEmbeddingWorkerAndHybridRetrievalTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    private static final class MockEmbeddingPort implements EmbeddingPort {
        private final String modelId;
        private final int dimensions;
        private final boolean available;
        private final AtomicInteger batchCalls = new AtomicInteger();

        MockEmbeddingPort(String modelId, int dimensions, boolean available) {
            this.modelId = modelId;
            this.dimensions = dimensions;
            this.available = available;
        }

        @Override
        public boolean isAvailable() {
            return available;
        }

        @Override
        public String activeModelId() {
            return modelId;
        }

        @Override
        public int dimensions() {
            return dimensions;
        }

        @Override
        public CompletableFuture<List<float[]>> embedBatch(List<String> texts) {
            batchCalls.incrementAndGet();
            List<float[]> out = new ArrayList<>(texts.size());
            for (String text : texts) {
                out.add(encode(text, dimensions));
            }
            return CompletableFuture.completedFuture(out);
        }

        private static float[] encode(String raw, int dim) {
            String lower = raw.toLowerCase(Locale.ROOT);
            float[] vec = new float[dim];
            // Axis 0: coffee / espresso / caffeine semantic cluster
            if (lower.contains("coffee") || lower.contains("espresso") || lower.contains("caffeine") || lower.contains("latte")) {
                vec[0] = 1.0f;
            }
            // Axis 1: travel / flight / hotel semantic cluster
            if (lower.contains("flight") || lower.contains("travel") || lower.contains("airport") || lower.contains("hotel")) {
                vec[1] = 1.0f;
            }
            // Axis 2: finance / budget / tax semantic cluster
            if (lower.contains("budget") || lower.contains("finance") || lower.contains("invoice")) {
                vec[2] = 1.0f;
            }
            // Axis 3: fallback neutral feature
            if (vec[0] == 0f && vec[1] == 0f && vec[2] == 0f) {
                vec[Math.min(3, dim - 1)] = 1.0f;
            }
            if (dim > 4) {
                vec[dim - 1] = 0.25f;
            }
            return vec;
        }
    }

    @Test
    public void asyncEmbeddingWorkerEmbedsFactsAndEpisodesAndActivatesTrueBm25PlusVectorRrf() throws Exception {
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        File root = tempFolder.newFolder("vault_embed_rrf");
        DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(root, clock::get, AgentLogger.SILENT);
        MockEmbeddingPort portAlpha = new MockEmbeddingPort("embed-alpha-v1", 4, true);

        try (DefaultMemoryService service = new DefaultMemoryService(
                vault, clock::get, true, portAlpha, AgentLogger.SILENT)) {

            // Fact A: purely semantic match for "caffeine drink" (uses "espresso", zero lexical overlap with "caffeine")
            MemoryFact semanticOnly = service.saveFact(
                    MemoryScope.GLOBAL, MemoryCategory.PREFERENCE,
                    "Morning Espresso",
                    "User drinks double espresso every morning at seven.",
                    List.of("morning"), List.of(), 0.85, "ep_1");

            // Fact B: BOTH lexical ("caffeine") AND semantic ("coffee") match -> should rank #1 in RRF!
            MemoryFact hybridMatch = service.saveFact(
                    MemoryScope.GLOBAL, MemoryCategory.PREFERENCE,
                    "Caffeine Coffee Habit",
                    "User tracks daily caffeine intake from pour-over coffee.",
                    List.of("caffeine"), List.of(), 0.85, "ep_2");

            // Fact C: lexical-only match with orthogonal vector (axis 2 finance, mentions "intake" only)
            MemoryFact lexicalOnly = service.saveFact(
                    MemoryScope.GLOBAL, MemoryCategory.FACT,
                    "Quarterly Budget Intake",
                    "Annual finance budget intake review is every Friday.",
                    List.of("finance"), List.of(), 0.85, "ep_3");

            // Also record an episode to verify async episode embedding
            MemoryEpisode ep = new MemoryEpisode(
                    "ep_live_1", "sess_1", "agent.chat", Modality.TEXT,
                    "user", "I need a coffee before my airport flight", 0.8, false, clock.get());
            service.recordEpisode(ep);

            assertNotNull(service.embeddingWorker());
            assertTrue("Async worker must finish queued batch",
                    service.embeddingWorker().flushAndAwait(3_000L));

            // Verify embeddings + model metadata persisted back to MemoryStore
            MemoryFact reloadedHybrid = vault.loadFact(hybridMatch.id());
            assertNotNull(reloadedHybrid);
            assertNotNull(reloadedHybrid.embeddingCopy());
            assertEquals("embed-alpha-v1", reloadedHybrid.embeddingModelId());
            assertEquals(4, reloadedHybrid.embeddingDimensions());
            assertEquals(AsyncEmbeddingWorker.EmbeddingState.FRESH,
                    service.embeddingWorker().stateOfFact(hybridMatch.id()));
            assertNotNull("Episode vector should be generated asynchronously",
                    service.embeddingWorker().episodeEmbeddingCopy("ep_live_1"));

            // Query with NO explicit queryEmbedding -> DefaultMemoryService live-embeds query via EmbeddingPort!
            List<MemoryHit> hits = service.retrieve(new MemoryQuery(
                    "caffeine intake", null, Set.of(MemoryScope.GLOBAL), 5, false));
            assertTrue("Expected at least 3 hits across BM25 + Vector", hits.size() >= 3);

            // Hybrid match (BM25 + Vector) must outrank both single-signal facts
            assertEquals(hybridMatch.id(), hits.get(0).fact().id());
            assertTrue("Top hit must fuse both bm25 and vec signals: " + hits.get(0).matchSource(),
                    hits.get(0).matchSource().contains("bm25") && hits.get(0).matchSource().contains("vec"));

            // Semantic-only fact ("Morning Espresso") must be recalled purely via vector channel
            MemoryHit espressoHit = hits.stream()
                    .filter(h -> semanticOnly.id().equals(h.fact().id()))
                    .findFirst()
                    .orElse(null);
            assertNotNull("Semantic-only fact must be recalled via live vector search", espressoHit);
            assertTrue(espressoHit.matchSource().contains("vec"));

            // Lexical-only fact still present via bm25
            assertTrue(hits.stream().anyMatch(h -> lexicalOnly.id().equals(h.fact().id())));
        }
    }

    @Test
    public void modelAndDimensionSwitchPreventsCrossModelCosineAndTriggersStaleRebuild() throws Exception {
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        File root = tempFolder.newFolder("vault_model_switch");
        DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(root, clock::get, AgentLogger.SILENT);
        MockEmbeddingPort portV1 = new MockEmbeddingPort("model-alpha", 4, true);

        try (DefaultMemoryService service = new DefaultMemoryService(
                vault, clock::get, true, portV1, AgentLogger.SILENT)) {

            MemoryFact fact = service.saveFact(
                    MemoryScope.GLOBAL, MemoryCategory.FACT,
                    "Espresso Routine",
                    "User enjoys single origin espresso.",
                    List.of("drink"), List.of(), 0.9, "ep_1");

            assertTrue(service.embeddingWorker().flushAndAwait(3_000L));
            MemoryFact withV1 = vault.loadFact(fact.id());
            assertNotNull(withV1);
            assertEquals("model-alpha", withV1.embeddingModelId());
            assertEquals(4, withV1.embeddingDimensions());

            // 1. Direct guard check: even with SAME dimension (4), a query tagged with "model-other"
            // MUST NEVER compute cosine similarity against a "model-alpha" vector!
            List<MemoryHit> crossModelHits = vault.searchVector(new MemoryQuery(
                    "coffee", new float[]{1f, 0f, 0f, 0f}, Set.of(MemoryScope.GLOBAL),
                    5, false, null, "model-other"), 5);
            assertTrue("Must never mix cosine similarity across different embedding models",
                    crossModelHits.isEmpty());

            // 2. Switch active EmbeddingPort to a new model with DIFFERENT dimension (6)
            MockEmbeddingPort portV2 = new MockEmbeddingPort("model-beta", 6, true);
            service.attachEmbeddingPort(portV2);
            assertTrue("Model switch must trigger stale reindex",
                    service.embeddingWorker().staleReindexCount() >= 1);
            assertTrue(service.embeddingWorker().flushAndAwait(3_000L));

            // Verify fact was smoothly rebuilt in the new 6-dim "model-beta" vector space
            MemoryFact withV2 = vault.loadFact(fact.id());
            assertNotNull(withV2);
            assertEquals("model-beta", withV2.embeddingModelId());
            assertEquals(6, withV2.embeddingDimensions());
            assertNotNull(withV2.embeddingCopy());
            assertEquals(6, withV2.embeddingCopy().length);
            assertEquals(AsyncEmbeddingWorker.EmbeddingState.FRESH,
                    service.embeddingWorker().stateOfFact(fact.id()));

            // Verify live vector retrieval works immediately on the rebuilt model-beta space
            List<MemoryHit> rebuiltHits = service.retrieve(new MemoryQuery(
                    "caffeine", null, Set.of(MemoryScope.GLOBAL), 5, false));
            assertFalse("Rebuilt vector space must recall semantic espresso fact", rebuiltHits.isEmpty());
            assertEquals(fact.id(), rebuiltHits.get(0).fact().id());
        }
    }
}
