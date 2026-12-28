package com.yovo.biz_agent.internal.kernel.memory;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.EmbeddingPort;
import com.yovo.biz_agent.internal.port.MemoryStore;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.memory.MemoryFact;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 异步实时向量化引擎：
 * <ul>
 *   <li>基于单线程低优先级队列 + 批量合并（batch coalescing），消费 {@link EmbeddingPort} 异步生成向量并回写 {@link MemoryStore}；</li>
 *   <li>严格校验 {@code (embeddingModelId, embeddingDimensions)}：检测到切换模型或维度变化时，自动将旧模型向量标记为 {@code STALE} 并排队后台重建；</li>
 *   <li>绝不拿不同模型或维度的向量混算余弦相似度。</li>
 * </ul>
 */
public final class AsyncEmbeddingWorker implements AutoCloseable {

    private static final String TAG = "AsyncEmbeddingWorker";
    private static final int DEFAULT_MAX_BATCH_SIZE = 16;
    private static final long DEFAULT_COALESCE_WINDOW_MS = 25L;
    private static final long EMBED_TIMEOUT_MS = 10_000L;

    public enum EmbeddingState {
        PENDING,
        FRESH,
        STALE,
        FAILED
    }

    private enum ItemKind {
        FACT,
        EPISODE,
        BARRIER
    }

    private record WorkItem(
            @NonNull ItemKind kind,
            @NonNull String id,
            @NonNull String text,
            @Nullable CountDownLatch barrier) {
    }

    private final MemoryStore store;
    private final AgentClock clock;
    private final AgentLogger logger;
    private final int maxBatchSize;
    private final long coalesceWindowMs;

    private final BlockingQueue<WorkItem> queue = new LinkedBlockingQueue<>();
    private final ConcurrentHashMap<String, EmbeddingState> factStates = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, float[]> episodeVectors = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, String> episodeVectorModels = new ConcurrentHashMap<>();
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicInteger processedBatches = new AtomicInteger(0);
    private final AtomicInteger staleReindexTriggers = new AtomicInteger(0);

    private volatile EmbeddingPort embeddingPort;
    private volatile String lastObservedModelId;
    private volatile int lastObservedDimensions;
    private Thread workerThread;

    public AsyncEmbeddingWorker(
            @NonNull MemoryStore store,
            @Nullable EmbeddingPort embeddingPort,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger) {
        this(store, embeddingPort, clock, logger, DEFAULT_MAX_BATCH_SIZE, DEFAULT_COALESCE_WINDOW_MS);
    }

    public AsyncEmbeddingWorker(
            @NonNull MemoryStore store,
            @Nullable EmbeddingPort embeddingPort,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            int maxBatchSize,
            long coalesceWindowMs) {
        this.store = Objects.requireNonNull(store, "store");
        this.embeddingPort = embeddingPort;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
        this.maxBatchSize = Math.max(1, maxBatchSize);
        this.coalesceWindowMs = Math.max(0L, coalesceWindowMs);
    }

    public synchronized void start() {
        if (running.compareAndSet(false, true)) {
            workerThread = new Thread(this::runLoop, "yo-memory-embed-worker");
            workerThread.setDaemon(true);
            workerThread.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 2));
            workerThread.start();
        }
    }

    /** 运行时切换 EmbeddingPort（模型或维度变更时自动将旧向量标为 STALE 并触发后台重建）。 */
    public void updateEmbeddingPort(@Nullable EmbeddingPort newPort) {
        this.embeddingPort = newPort;
        checkModelVersionAndReindexIfStale();
    }

    @Nullable
    public EmbeddingPort embeddingPort() {
        return embeddingPort;
    }

    public boolean isEmbeddingAvailable() {
        EmbeddingPort port = this.embeddingPort;
        return port != null && port.isAvailable() && port.dimensions() > 0;
    }

    public void enqueueFact(@NonNull MemoryFact fact) {
        Objects.requireNonNull(fact, "fact");
        if (!isEmbeddingAvailable()) {
            return;
        }
        start();
        checkModelVersionAndReindexIfStale();
        factStates.put(fact.id(), EmbeddingState.PENDING);
        queue.offer(new WorkItem(ItemKind.FACT, fact.id(), buildEmbeddingText(fact), null));
    }

    public void enqueueFactId(@NonNull String factId) {
        MemoryFact fact = store.loadFact(factId);
        if (fact != null) {
            enqueueFact(fact);
        }
    }

    public void enqueueEpisode(@NonNull MemoryEpisode episode) {
        Objects.requireNonNull(episode, "episode");
        if (!isEmbeddingAvailable() || episode.content().isBlank()) {
            return;
        }
        start();
        checkModelVersionAndReindexIfStale();
        queue.offer(new WorkItem(ItemKind.EPISODE, episode.id(), episode.content().trim(), null));
    }

    /**
     * 检查当前激活的 {@code (embeddingModelId, embeddingDimensions)} 是否与已有事实一致；
     * 若发生模型切换或维度变化，将全部过期向量标记为 {@code STALE}、清空旧向量防止混算并排队重建。
     */
    public synchronized int checkModelVersionAndReindexIfStale() {
        EmbeddingPort port = this.embeddingPort;
        if (port == null || !port.isAvailable() || port.dimensions() <= 0) {
            return 0;
        }
        String currentModel = port.activeModelId();
        int currentDim = port.dimensions();
        boolean modelChanged = !Objects.equals(lastObservedModelId, currentModel)
                || lastObservedDimensions != currentDim;

        if (modelChanged) {
            episodeVectors.clear();
            episodeVectorModels.clear();
        }

        List<MemoryFact> facts = store instanceof BiTemporalFactStore biStore
                ? biStore.listAllFacts(null)
                : store.listActiveFacts(null);

        int staleCount = 0;
        for (MemoryFact fact : facts) {
            if (!fact.isCurrentlyActive()) {
                continue;
            }
            boolean hasValidVec = fact.matchesEmbeddingSpace(currentModel, currentDim);
            if (!hasValidVec) {
                boolean hadOldVector = fact.embeddingCopy() != null;
                if (hadOldVector) {
                    // 立即剥离旧模型向量，确保在重建完成前绝不会与新模型查询向量混算余弦相似度
                    MemoryFact cleared = fact.withEmbedding(null, null, 0, clock.nowMs());
                    store.upsertFact(cleared);
                }
                factStates.put(fact.id(), EmbeddingState.STALE);
                start();
                queue.offer(new WorkItem(ItemKind.FACT, fact.id(), buildEmbeddingText(fact), null));
                staleCount++;
            } else {
                factStates.put(fact.id(), EmbeddingState.FRESH);
            }
        }

        if (staleCount > 0 && modelChanged && lastObservedDimensions > 0) {
            staleReindexTriggers.incrementAndGet();
            logger.i(TAG, "Embedding model/dimension changed (" + lastObservedModelId + "/"
                    + lastObservedDimensions + " -> " + currentModel + "/" + currentDim
                    + "), marked " + staleCount + " facts STALE for rebuild");
        }
        lastObservedModelId = currentModel;
        lastObservedDimensions = currentDim;
        return staleCount;
    }

    /** 阻塞等待当前队列中的全部向量化任务处理完毕（供 Sleep-Time 巩固与确定性单测使用）。 */
    public boolean flushAndAwait(long timeoutMs) {
        if (!running.get()) {
            return true;
        }
        CountDownLatch latch = new CountDownLatch(1);
        queue.offer(new WorkItem(ItemKind.BARRIER, "", "", latch));
        try {
            return latch.await(Math.max(1L, timeoutMs), TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @Nullable
    public EmbeddingState stateOfFact(@NonNull String factId) {
        return factStates.get(factId);
    }

    @Nullable
    public float[] episodeEmbeddingCopy(@NonNull String episodeId) {
        EmbeddingPort port = this.embeddingPort;
        if (port == null || !port.isAvailable()) {
            return null;
        }
        String storedModel = episodeVectorModels.get(episodeId);
        float[] vec = episodeVectors.get(episodeId);
        if (vec == null || vec.length != port.dimensions()) {
            return null;
        }
        if (port.activeModelId() != null && !port.activeModelId().equals(storedModel)) {
            return null;
        }
        return vec.clone();
    }

    public int processedBatchCount() {
        return processedBatches.get();
    }

    public int staleReindexCount() {
        return staleReindexTriggers.get();
    }

    public synchronized void shutdown() {
        running.set(false);
        if (workerThread != null) {
            workerThread.interrupt();
            workerThread = null;
        }
        WorkItem pending;
        while ((pending = queue.poll()) != null) {
            if (pending.barrier() != null) {
                pending.barrier().countDown();
            }
        }
    }

    @Override
    public void close() {
        shutdown();
    }

    private void runLoop() {
        while (running.get()) {
            try {
                WorkItem first = queue.poll(200L, TimeUnit.MILLISECONDS);
                if (first == null) {
                    continue;
                }
                List<WorkItem> drained = new ArrayList<>(maxBatchSize);
                List<CountDownLatch> barriers = new ArrayList<>();
                collectItem(first, drained, barriers);

                if (barriers.isEmpty() && coalesceWindowMs > 0L && drained.size() < maxBatchSize) {
                    long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(coalesceWindowMs);
                    while (drained.size() < maxBatchSize && running.get()) {
                        long remainNs = deadline - System.nanoTime();
                        if (remainNs <= 0L) {
                            break;
                        }
                        WorkItem next = queue.poll(remainNs, TimeUnit.NANOSECONDS);
                        if (next == null) {
                            break;
                        }
                        collectItem(next, drained, barriers);
                        if (!barriers.isEmpty()) {
                            break;
                        }
                    }
                }
                // 快速排空队列里已在等待的项（直到满批或遇到屏障）
                while (drained.size() < maxBatchSize) {
                    WorkItem peek = queue.peek();
                    if (peek == null) {
                        break;
                    }
                    WorkItem polled = queue.poll();
                    if (polled == null) {
                        break;
                    }
                    collectItem(polled, drained, barriers);
                    if (polled.kind() == ItemKind.BARRIER) {
                        break;
                    }
                }

                if (!drained.isEmpty()) {
                    processBatch(drained);
                }
                for (CountDownLatch latch : barriers) {
                    latch.countDown();
                }
            } catch (InterruptedException ex) {
                if (!running.get()) {
                    Thread.currentThread().interrupt();
                    return;
                }
            } catch (RuntimeException ex) {
                logger.e(TAG, "Unexpected error in async embedding loop", ex);
            }
        }
    }

    private static void collectItem(
            @NonNull WorkItem item,
            @NonNull List<WorkItem> batch,
            @NonNull List<CountDownLatch> barriers) {
        if (item.kind() == ItemKind.BARRIER) {
            if (item.barrier() != null) {
                barriers.add(item.barrier());
            }
            return;
        }
        batch.add(item);
    }

    private void processBatch(@NonNull List<WorkItem> rawItems) {
        EmbeddingPort port = this.embeddingPort;
        if (port == null || !port.isAvailable() || port.dimensions() <= 0) {
            return;
        }
        // 同批去重合并（保留同 id 最新文本）
        Map<String, WorkItem> dedup = new LinkedHashMap<>();
        for (WorkItem item : rawItems) {
            dedup.put(item.kind().name() + ":" + item.id(), item);
        }
        List<WorkItem> items = new ArrayList<>(dedup.values());
        List<String> texts = new ArrayList<>(items.size());
        for (WorkItem item : items) {
            texts.add(item.text());
        }

        String modelId = port.activeModelId();
        int expectedDim = port.dimensions();

        try {
            CompletableFuture<List<float[]>> future = port.embedBatch(texts);
            List<float[]> vectors = future.get(EMBED_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (vectors == null || vectors.size() != items.size()) {
                logger.w(TAG, "Embedding batch size mismatch: expected=" + items.size()
                        + " actual=" + (vectors == null ? -1 : vectors.size()));
                markFailed(items);
                return;
            }
            // 在写回前再次校验模型未被中途切换
            if (!Objects.equals(modelId, port.activeModelId()) || expectedDim != port.dimensions()) {
                logger.w(TAG, "Embedding model switched mid-batch; discarding stale batch results");
                markStale(items);
                return;
            }

            long now = clock.nowMs();
            for (int i = 0; i < items.size(); i++) {
                WorkItem item = items.get(i);
                float[] vec = vectors.get(i);
                if (vec == null || vec.length != expectedDim) {
                    logger.w(TAG, "Discarding mismatched vector dim for id=" + item.id()
                            + " expected=" + expectedDim
                            + " actual=" + (vec == null ? -1 : vec.length));
                    if (item.kind() == ItemKind.FACT) {
                        factStates.put(item.id(), EmbeddingState.FAILED);
                    }
                    continue;
                }
                if (item.kind() == ItemKind.FACT) {
                    MemoryFact latest = store.loadFact(item.id());
                    if (latest != null && latest.isCurrentlyActive()) {
                        MemoryFact updated = latest.withEmbedding(vec, modelId, expectedDim, now);
                        store.upsertFact(updated);
                        factStates.put(item.id(), EmbeddingState.FRESH);
                    }
                } else if (item.kind() == ItemKind.EPISODE) {
                    episodeVectors.put(item.id(), vec.clone());
                    if (modelId != null) {
                        episodeVectorModels.put(item.id(), modelId);
                    }
                }
            }
            processedBatches.incrementAndGet();
        } catch (Exception ex) {
            logger.e(TAG, "Failed to embed batch size=" + items.size(), ex);
            markFailed(items);
        }
    }

    private void markFailed(@NonNull List<WorkItem> items) {
        for (WorkItem item : items) {
            if (item.kind() == ItemKind.FACT) {
                factStates.put(item.id(), EmbeddingState.FAILED);
            }
        }
    }

    private void markStale(@NonNull List<WorkItem> items) {
        for (WorkItem item : items) {
            if (item.kind() == ItemKind.FACT) {
                factStates.put(item.id(), EmbeddingState.STALE);
            }
        }
    }

    @NonNull
    public static String buildEmbeddingText(@NonNull MemoryFact fact) {
        StringBuilder sb = new StringBuilder();
        if (!fact.title().isBlank()) {
            sb.append(fact.title()).append(": ");
        }
        sb.append(fact.content());
        if (fact.hasTriple()) {
            sb.append(" [").append(fact.subject()).append(' ')
                    .append(fact.predicate()).append(' ')
                    .append(fact.objectValue()).append(']');
        }
        return sb.toString().trim();
    }
}
