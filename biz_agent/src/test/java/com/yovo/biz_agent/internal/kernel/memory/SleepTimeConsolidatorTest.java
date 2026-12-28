package com.yovo.biz_agent.internal.kernel.memory;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_agent.agents.memory_curator.MemoryCuratorPlugin;
import com.yovo.biz_agent.api.MemoryApi;
import com.yovo.biz_agent.internal.kernel.cognition.WorkingBeliefState;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.MemoryService;
import com.yovo.biz_agent.model.agent.Modality;
import com.yovo.biz_agent.model.cognition.WorkingBeliefSnapshot;
import com.yovo.biz_agent.model.memory.CoreMemoryBlock;
import com.yovo.biz_agent.model.memory.MemoryBackendMode;
import com.yovo.biz_agent.model.memory.MemoryCategory;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.memory.MemoryFact;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryQuery;
import com.yovo.biz_agent.model.memory.MemoryScope;
import com.yovo.biz_agent.spi.WorkflowGraph;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

public final class SleepTimeConsolidatorTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void fullSixStateFsmWithLlmExtractionSyncsCoreBlocksAndAdvancesWatermark() throws Exception {
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        File root = tempFolder.newFolder("vault_sleep_llm");
        DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(root, clock::get, AgentLogger.SILENT);
        BiTemporalConflictResolver resolver = new BiTemporalConflictResolver(vault, clock::get);

        vault.appendEpisode(new MemoryEpisode(
                "ep_1", "sess_1", "agent.chat", Modality.TEXT,
                "user", "I moved to Shanghai and always reply concisely.", 0.9, false, clock.get()));

        SleepTimeConsolidator.ConsolidationLlmInvoker mockLlm = new SleepTimeConsolidator.ConsolidationLlmInvoker() {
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
                              "category": "PROFILE",
                              "title": "User City",
                              "content": "User lives in Shanghai",
                              "subject": "user",
                              "predicate": "lives_in",
                              "objectValue": "Shanghai",
                              "confidence": 0.94,
                              "importance": 0.90,
                              "tags": ["location"],
                              "sourceEpisodeIds": ["ep_1"]
                            },
                            {
                              "category": "PROCEDURAL",
                              "title": "Reply Style",
                              "content": "Always keep answers concise with bullet points",
                              "subject": "user",
                              "predicate": "procedural_reply_style",
                              "objectValue": "Always keep answers concise",
                              "confidence": 0.91,
                              "importance": 0.92,
                              "tags": ["procedural"],
                              "sourceEpisodeIds": ["ep_1"]
                            }
                          ],
                          "relations": [
                            {"source": "user", "relation": "LIVES_IN", "target": "Shanghai", "confidence": 0.94}
                          ],
                          "coreUpdates": {
                            "USER": ["Lives in Shanghai"],
                            "ACTIVE_CONTEXT": ["Settling into Shanghai office"]
                          }
                        }
                        """;
            }
        };

        List<SleepTimeConsolidator.ConsolidationState> trace = Collections.synchronizedList(new ArrayList<>());
        try (SleepTimeConsolidator consolidator = new SleepTimeConsolidator(
                vault, resolver, null, mockLlm, clock::get, AgentLogger.SILENT)) {
            consolidator.addStateListener((from, to) -> trace.add(to));

            SleepTimeConsolidator.ConsolidationReport report = consolidator.consolidateSynchronously();
            assertTrue(report.succeeded());
            assertFalse(report.usedFallbackExtractor());
            assertTrue(report.watermarkAdvanced());
            assertEquals(1, report.episodesProcessed());
            assertEquals(2, report.factsCommitted());
            assertEquals(2, report.coreBlocksUpdated());
            assertEquals(SleepTimeConsolidator.ConsolidationState.DORMANT, consolidator.currentState());

            // Verify exact 6-state FSM progression
            assertEquals(List.of(
                    SleepTimeConsolidator.ConsolidationState.SCHEDULED,
                    SleepTimeConsolidator.ConsolidationState.EXTRACTING,
                    SleepTimeConsolidator.ConsolidationState.RESOLVING,
                    SleepTimeConsolidator.ConsolidationState.EMBEDDING,
                    SleepTimeConsolidator.ConsolidationState.CORE_SYNCING,
                    SleepTimeConsolidator.ConsolidationState.DORMANT), trace);

            // Verify facts (including PROCEDURAL), CoreMemoryBlocks, and watermark advancement
            List<MemoryFact> active = vault.listActiveFacts(MemoryScope.GLOBAL);
            assertEquals(2, active.size());
            assertTrue(active.stream().anyMatch(f -> f.category() == MemoryCategory.PROCEDURAL));
            CoreMemoryBlock userBlock = vault.loadCoreBlock(MemoryService.CORE_KEY_USER);
            CoreMemoryBlock ctxBlock = vault.loadCoreBlock(MemoryService.CORE_KEY_ACTIVE_CONTEXT);
            assertNotNull(userBlock);
            assertNotNull(ctxBlock);
            assertTrue(userBlock.content().contains("Shanghai"));
            assertTrue(ctxBlock.content().contains("Settling into Shanghai office"));
            assertTrue("Watermark must advance after commit", vault.listUnconsolidatedEpisodes(20).isEmpty());
        }
    }

    @Test
    public void offlineLlmGracefullyDegradesToRuleBasedExtractor() throws Exception {
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        File root = tempFolder.newFolder("vault_sleep_offline");
        DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(root, clock::get, AgentLogger.SILENT);
        BiTemporalConflictResolver resolver = new BiTemporalConflictResolver(vault, clock::get);

        vault.appendEpisode(new MemoryEpisode(
                "ep_off_1", "sess_1", "agent.chat", Modality.TEXT,
                "user", "我搬到深圳了", 0.9, false, clock.get()));
        vault.appendEpisode(new MemoryEpisode(
                "ep_off_2", "sess_1", "agent.chat", Modality.TEXT,
                "user", "以后不要在开会时打扰我", 0.9, false, clock.get() + 1_000L));

        SleepTimeConsolidator.ConsolidationLlmInvoker offlineLlm = new SleepTimeConsolidator.ConsolidationLlmInvoker() {
            @Override
            public boolean isAvailable() {
                return false;
            }

            @Override
            public String extractJson(List<MemoryEpisode> episodes, String existingCoreContext) {
                throw new AssertionError("Should not invoke offline LLM");
            }
        };

        try (SleepTimeConsolidator consolidator = new SleepTimeConsolidator(
                vault, resolver, null, offlineLlm, clock::get, AgentLogger.SILENT)) {
            SleepTimeConsolidator.ConsolidationReport report = consolidator.consolidateSynchronously();
            assertTrue(report.succeeded());
            assertTrue("Offline LLM must degrade to rule-based extractor", report.usedFallbackExtractor());
            assertTrue(report.watermarkAdvanced());
            assertEquals(2, report.factsCommitted());

            List<MemoryFact> facts = vault.listActiveFacts(MemoryScope.GLOBAL);
            assertTrue(facts.stream().anyMatch(f -> "lives_in".equals(f.predicate()) && "深圳".equals(f.objectValue())));
            assertTrue(facts.stream().anyMatch(f -> f.category() == MemoryCategory.PROCEDURAL));
            assertTrue(vault.listUnconsolidatedEpisodes(20).isEmpty());
        }
    }

    @Test
    public void userActivityResumedYieldsScheduledAndInFlightConsolidationWithoutAdvancingWatermark() throws Exception {
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        File root = tempFolder.newFolder("vault_sleep_yield");
        DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(root, clock::get, AgentLogger.SILENT);
        BiTemporalConflictResolver resolver = new BiTemporalConflictResolver(vault, clock::get);

        vault.appendEpisode(new MemoryEpisode(
                "ep_y1", "sess_1", "agent.chat", Modality.TEXT,
                "user", "我住在杭州", 0.8, false, clock.get()));

        // Case 1: Yield while SCHEDULED cancels pending timer immediately
        try (SleepTimeConsolidator consolidator = new SleepTimeConsolidator(
                vault, resolver, null, null, clock::get, AgentLogger.SILENT)) {
            CompletableFuture<SleepTimeConsolidator.ConsolidationReport> scheduled =
                    consolidator.scheduleAfterDelay(10_000L);
            assertNotNull(scheduled);
            assertEquals(SleepTimeConsolidator.ConsolidationState.SCHEDULED, consolidator.currentState());

            consolidator.onUserActivityResumed();
            assertEquals(SleepTimeConsolidator.ConsolidationState.DORMANT, consolidator.currentState());
            assertEquals("Episodes must remain unconsolidated after yield",
                    1, vault.listUnconsolidatedEpisodes(10).size());
        }

        // Case 2: Yield while EXTRACTING aborts before committing watermark
        CountDownLatch enteredExtract = new CountDownLatch(1);
        CountDownLatch releaseExtract = new CountDownLatch(1);
        SleepTimeConsolidator.ConsolidationLlmInvoker slowLlm = new SleepTimeConsolidator.ConsolidationLlmInvoker() {
            @Override
            public boolean isAvailable() {
                return true;
            }

            @Override
            public String extractJson(List<MemoryEpisode> episodes, String existingCoreContext) throws Exception {
                enteredExtract.countDown();
                releaseExtract.await(3, TimeUnit.SECONDS);
                return "{\"facts\":[{\"category\":\"PROFILE\",\"title\":\"City\",\"content\":\"Lives in Hangzhou\",\"subject\":\"user\",\"predicate\":\"lives_in\",\"objectValue\":\"Hangzhou\",\"confidence\":0.9}]}";
            }
        };

        try (SleepTimeConsolidator consolidator = new SleepTimeConsolidator(
                vault, resolver, null, slowLlm, clock::get, AgentLogger.SILENT)) {
            CompletableFuture<SleepTimeConsolidator.ConsolidationReport> runFuture = consolidator.triggerAsyncNow();
            assertNotNull(runFuture);
            assertTrue("Must enter EXTRACTING", enteredExtract.await(3, TimeUnit.SECONDS));
            assertEquals(SleepTimeConsolidator.ConsolidationState.EXTRACTING, consolidator.currentState());

            consolidator.onUserActivityResumed();
            releaseExtract.countDown();

            SleepTimeConsolidator.ConsolidationReport report = runFuture.get(3, TimeUnit.SECONDS);
            assertTrue(report.yieldedToUser());
            assertFalse(report.watermarkAdvanced());
            assertEquals(SleepTimeConsolidator.ConsolidationState.DORMANT, consolidator.currentState());
            assertEquals(1, vault.listUnconsolidatedEpisodes(10).size());
        }
    }

    @Test
    public void llmExtractionFailureNeverAdvancesWatermark() throws Exception {
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        File root = tempFolder.newFolder("vault_sleep_fail");
        DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(root, clock::get, AgentLogger.SILENT);
        BiTemporalConflictResolver resolver = new BiTemporalConflictResolver(vault, clock::get);

        vault.appendEpisode(new MemoryEpisode(
                "ep_f1", "sess_1", "agent.chat", Modality.TEXT,
                "user", "My name is Bob", 0.85, false, clock.get()));

        SleepTimeConsolidator.ConsolidationLlmInvoker failingLlm = new SleepTimeConsolidator.ConsolidationLlmInvoker() {
            @Override
            public boolean isAvailable() {
                return true;
            }

            @Override
            public String extractJson(List<MemoryEpisode> episodes, String existingCoreContext) {
                throw new IllegalStateException("budget_exhausted");
            }
        };

        try (SleepTimeConsolidator consolidator = new SleepTimeConsolidator(
                vault, resolver, null, failingLlm, clock::get, AgentLogger.SILENT)) {
            SleepTimeConsolidator.ConsolidationReport report = consolidator.consolidateSynchronously();
            assertFalse(report.succeeded());
            assertFalse(report.watermarkAdvanced());
            assertEquals(SleepTimeConsolidator.ConsolidationState.DORMANT, consolidator.currentState());
            assertEquals("Failed run must preserve unconsolidated episodes for retry",
                    1, vault.listUnconsolidatedEpisodes(10).size());
        }
    }

    @Test
    public void workingBeliefStatePersistsAtomicallyAndRecoversAcrossRestart() throws Exception {
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        File snapFile = new File(tempFolder.newFolder("belief_store"), "working_belief.json");

        // Also verify zero-arg constructor remains backward compatible
        WorkingBeliefState inMemoryDefault = new WorkingBeliefState();
        inMemoryDefault.recordPerceptionNote("Quiet room");
        assertEquals(1, inMemoryDefault.snapshot().recentPerceptionNotes().size());

        // Persisted WorkingBeliefState writes atomically and redacts secrets
        WorkingBeliefState state1 = new WorkingBeliefState(clock::get, snapFile, AgentLogger.SILENT);
        state1.upsertTask("task_1", "Draft CES keynote outline", "RUNNING");
        state1.addInsight("ins_1", "system2",
                "Avoid leaking token sk-proj-99887766554433221100 in summary", 2);
        state1.recordPerceptionNote("User entered quiet office");
        assertTrue(snapFile.exists());

        String onDisk = Files.readString(snapFile.toPath(), StandardCharsets.UTF_8);
        assertFalse(onDisk.contains("99887766554433221100"));
        assertTrue(onDisk.contains("sk-***REDACTED***"));

        // Simulate process restart with a brand new WorkingBeliefState instance
        WorkingBeliefState restored = new WorkingBeliefState(clock::get, snapFile, AgentLogger.SILENT);
        WorkingBeliefSnapshot snap = restored.snapshot();
        assertEquals(3L, snap.version());
        assertEquals(1, snap.runningTasks().size());
        assertEquals("task_1", snap.runningTasks().get(0).taskId());
        assertEquals("Draft CES keynote outline", snap.runningTasks().get(0).goal());
        assertEquals(1, snap.pendingInsights().size());
        assertEquals("ins_1", snap.pendingInsights().get(0).insightId());
        assertEquals(List.of("User entered quiet office"), snap.recentPerceptionNotes());

        // Corrupt file recovery: quarantines corrupt file instead of crashing
        Files.writeString(snapFile.toPath(), "{not valid json", StandardCharsets.UTF_8);
        WorkingBeliefState afterCorrupt = new WorkingBeliefState(clock::get, snapFile, AgentLogger.SILENT);
        assertTrue(afterCorrupt.snapshot().isEmpty());

        // MemoryCuratorPlugin supports both zero-arg and SleepTime delegate bridge
        MemoryCuratorPlugin defaultPlugin = new MemoryCuratorPlugin();
        assertEquals(MemoryCuratorPlugin.AGENT_ID, defaultPlugin.spec().descriptor().id());
        MemoryCuratorPlugin delegatedPlugin = new MemoryCuratorPlugin(ctx ->
                new MemoryCuratorPlugin.ConsolidationOutcome(1, 1, 1, 1, true, "ok"));
        assertNotNull(delegatedPlugin.workflowGraph());
    }

    @Test
    public void memoryCuratorPluginFourStageWorkflowConsolidatesBiTemporalAndProceduralFacts() throws Exception {
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        File root = tempFolder.newFolder("vault_curator_wf");
        DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(root, clock::get, AgentLogger.SILENT);
        try (DefaultMemoryService mem = new DefaultMemoryService(vault, clock::get, true)) {
            mem.recordEpisode(new MemoryEpisode(
                    "ep_cur_1", "sess_1", "agent.chat", Modality.TEXT,
                    "user", "我喜欢喝美式咖啡，不加糖", 0.8, false, clock.get()));
            mem.recordEpisode(new MemoryEpisode(
                    "ep_cur_2", "sess_1", "agent.chat", Modality.TEXT,
                    "user", "以后回答请简短一些", 0.9, false, clock.get() + 1_000L));

            MemoryCuratorPlugin plugin = new MemoryCuratorPlugin();
            WorkflowGraph graph = plugin.workflowGraph();
            WorkflowGraph.WorkflowContext ctx = buildWorkflowContext(mem, clock);

            Map<String, Object> state = new LinkedHashMap<>();
            String nodeId = graph.startNodeId();
            WorkflowGraph.StepResult finalResult = null;
            for (int step = 0; step < 10; step++) {
                WorkflowGraph.StepResult res = graph.findNode(nodeId).execute(Map.copyOf(state), ctx);
                if (res instanceof WorkflowGraph.StepResult.Next next) {
                    state.putAll(next.stateDelta());
                    nodeId = next.nextNodeId();
                } else {
                    finalResult = res;
                    break;
                }
            }
            assertTrue(finalResult instanceof WorkflowGraph.StepResult.Complete);
            List<MemoryFact> facts = mem.listActiveFacts(null);
            assertEquals(2, facts.size());
            assertTrue(facts.stream().anyMatch(f -> f.category() == MemoryCategory.PREFERENCE));
            assertTrue(facts.stream().anyMatch(f -> f.category() == MemoryCategory.PROCEDURAL));
            CoreMemoryBlock userBlock = vault.loadCoreBlock(MemoryService.CORE_KEY_USER);
            assertNotNull(userBlock);
            assertTrue(userBlock.content().contains("美式咖啡"));
        }
    }

    private static WorkflowGraph.WorkflowContext buildWorkflowContext(
            DefaultMemoryService mem,
            AtomicLong clock) {
        MemoryApi api = new MemoryApi() {
            @Override
            public MemoryBackendMode mode() {
                return mem.mode();
            }

            @Override
            public boolean isEnabled() {
                return mem.isEnabled();
            }

            @Override
            public void setEnabled(boolean enabled) {
                mem.setEnabled(enabled);
            }

            @Override
            public List<MemoryHit> search(MemoryQuery query) {
                return mem.retrieve(query);
            }

            @Override
            public void appendCoreBlock(String key, String addition) {
                mem.appendCoreBlock(key, addition, 1_600);
            }

            @Override
            public void compact() {
                mem.compact();
            }

            @Override
            public String exportMarkdownReport() {
                return mem.exportMarkdownReport();
            }
        };
        return new WorkflowGraph.WorkflowContext() {
            @Override
            public String runId() {
                return "wf_test";
            }

            @Override
            public String traceId() {
                return "trace_test";
            }

            @Override
            public long nowMs() {
                return clock.get();
            }

            @Override
            public MemoryApi memory() {
                return api;
            }

            @Override
            public List<MemoryEpisode> recentEpisodes(int limit) {
                return mem.recentEpisodes(limit);
            }

            @Override
            public void upsertMemoryFact(MemoryFact fact) {
                mem.upsertFact(fact);
            }

            @Override
            public void logInfo(String message) {
            }
        };
    }
}
