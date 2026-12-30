package com.yovo.biz_agent.internal.kernel.memory;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.EmbeddingPort;
import com.yovo.biz_agent.model.agent.Modality;
import com.yovo.biz_agent.model.memory.MemoryCategory;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.memory.MemoryFact;
import com.yovo.biz_agent.model.memory.MemoryScope;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

public final class SleepTimeAndMemoryHygieneTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void sleepTimeConsolidatorExecutesLlmExtractionOnWorkExecutorOffTimerThread() throws Exception {
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        File root = tempFolder.newFolder("vault_off_timer");
        DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(root, clock::get, AgentLogger.SILENT);
        BiTemporalConflictResolver resolver = new BiTemporalConflictResolver(vault, clock::get);

        vault.appendEpisode(new MemoryEpisode(
                "ep_off_1", "sess_1", "agent.chat", Modality.TEXT,
                "user", "Remember I prefer dark roast coffee.", 0.9, false, clock.get()));

        ScheduledExecutorService timerExec = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "test-timer-thread");
            t.setDaemon(true);
            return t;
        });
        ExecutorService workExec = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "test-work-thread");
            t.setDaemon(true);
            return t;
        });
        AtomicReference<String> llmThreadName = new AtomicReference<>();

        SleepTimeConsolidator.ConsolidationLlmInvoker invoker = new SleepTimeConsolidator.ConsolidationLlmInvoker() {
            @Override
            public boolean isAvailable() {
                return true;
            }

            @NonNull
            @Override
            public String extractJson(@NonNull List<MemoryEpisode> episodes, @NonNull String existingCoreContext) {
                llmThreadName.set(Thread.currentThread().getName());
                return "{\"facts\":[{\"content\":\"User prefers dark roast coffee\",\"category\":\"PREFERENCE\","
                        + "\"subject\":\"user\",\"predicate\":\"coffee_pref\",\"objectValue\":\"dark roast\","
                        + "\"confidence\":0.9,\"importance\":0.8}],\"relations\":[],\"coreUpdates\":{}}";
            }
        };

        try (SleepTimeConsolidator consolidator = new SleepTimeConsolidator(
                vault, resolver, null, invoker, clock::get, AgentLogger.SILENT,
                timerExec, workExec, 0L, 1, 10)) {
            CompletableFuture<SleepTimeConsolidator.ConsolidationReport> future = consolidator.triggerAsyncNow();
            SleepTimeConsolidator.ConsolidationReport report = future.get(5, TimeUnit.SECONDS);
            assertTrue(report.succeeded());
            assertEquals("test-work-thread", llmThreadName.get());
            assertNotEquals("test-timer-thread", llmThreadName.get());
        } finally {
            timerExec.shutdownNow();
            workExec.shutdownNow();
        }
    }

    @Test
    public void forgetFactPrunesAsyncEmbeddingWorkerStateTable() throws Exception {
        AtomicLong clock = new AtomicLong(1_700_000_000_000L);
        File root = tempFolder.newFolder("vault_prune_embed");
        DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(root, clock::get, AgentLogger.SILENT);
        EmbeddingPort fakeEmbed = new EmbeddingPort() {
            @Override
            public boolean isAvailable() {
                return true;
            }

            @Override
            public boolean isConfigured() {
                return true;
            }

            @Nullable
            @Override
            public String activeModelId() {
                return "embed-test";
            }

            @Override
            public int dimensions() {
                return 4;
            }

            @NonNull
            @Override
            public CompletableFuture<List<float[]>> embedBatch(@NonNull List<String> texts) {
                List<float[]> vecs = new ArrayList<>(texts.size());
                for (int i = 0; i < texts.size(); i++) {
                    vecs.add(new float[]{0.5f, 0.5f, 0.5f, 0.5f});
                }
                return CompletableFuture.completedFuture(vecs);
            }
        };

        try (DefaultMemoryService mem = new DefaultMemoryService(vault, clock::get, true, fakeEmbed, AgentLogger.SILENT)) {
            MemoryFact fact = mem.saveFact(
                    MemoryScope.GLOBAL, MemoryCategory.FACT,
                    "Project Secret", "Project Apollo launches in July",
                    List.of("apollo"), List.of(), 0.9, null);
            assertTrue(mem.embeddingWorker().flushAndAwait(3_000L));
            assertEquals(AsyncEmbeddingWorker.EmbeddingState.FRESH, mem.embeddingWorker().stateOfFact(fact.id()));

            mem.forgetByTopic("Apollo");
            assertNull("Forgetting fact must prune AsyncEmbeddingWorker.factStates",
                    mem.embeddingWorker().stateOfFact(fact.id()));
        }
    }
}
