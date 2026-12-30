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
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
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
 *   <li>基于单线程低优先级队列 + 批量合并（batch coalescing）与 O(1) 在途去重集合，
 *       消费 {@link EmbeddingPort} 异步生成向量并回写 {@link MemoryStore}；</li>
 *   <li>以 {@link EmbeddingPort#isConfigured()} 作为入队门禁，支持首次响应前 {@code dimensions() == 0} 的延迟探测；</li>
 *   <li>严格校验 {@code (embeddingModelId, embeddingDimensions)}：仅在模型/维度变更或显式启动/重开时执行全量过期扫描重建，
 *       绝不混算不同模型或维度的余弦相似度。</li>
 * </ul>
 */
public final class AsyncEmbeddingWorker implements AutoCloseable {

    private static final String TAG = "AsyncEmbeddingWorker";
    private static final int DEFAULT_MAX_BATCH_SIZE = 16;
    private static final long DEFAULT_COALESCE_WINDOW_MS = 25L;
    private static final long EMBED_TIMEOUT_MS = 10_000L;
    private static final int MAX_IN_FLIGHT_IDS = 2_048;
    private static final int MAX_EPISODE_VECTOR_CACHE = 512;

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

    private record CachedEpisodeVector(
            @Nullable String modelId,
            @NonNull float[] vector) {
    }

    private final MemoryStore store;
    private final AgentClock clock;
    private final AgentLogger logger;
    private final int maxBatchSize;
    private final long coalesceWindowMs;

    private final BlockingQueue<WorkItem> queue = new LinkedBlockingQueue<>();
    private final Set<String> inFlightFactIds = ConcurrentHashMap.newKeySet();
    private final Set<String> inFlightEpisodeIds = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<String, EmbeddingState> factStates = new ConcurrentHashMap<>();
    private final Map<String, CachedEpisodeVector> episodeVectorLru =
            new LinkedHashMap<>(64, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, CachedEpisodeVector> eldest) {
                    return size() > MAX_EPISODE_VECTOR_CACHE;
                }
            };
    private final AtomicBoolean running = new AtomicBoolean(false);
    private final AtomicInteger processedBatches = new AtomicInteger(0);
    private final AtomicInteger staleReindexTriggers = new AtomicInteger(0);
    private final AtomicInteger stalenessScanCount = new AtomicInteger(0);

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
    public void updateEmbeddingPort(@Nullable EmbeddingPort targetPort) {
        this.embeddingPort = targetPort;
        if (targetPort != null && targetPort.isConfigured()) {
            checkModelVersionAndReindexIfStale();
        }
    }

    @Nullable
    public EmbeddingPort embeddingPort() {
        return embeddingPort;
    }

    public boolean isEmbeddingAvailable() {
        EmbeddingPort port = this.embeddingPort;
        return port != null && port.isConfigured();
    }

    /**
     * O(1) 去重投递事实向量化任务（绝不在常规入队路径执行全表扫描）。
     */
    public void enqueueFact(@NonNull MemoryFact fact) {
        Objects.requireNonNull(fact, "fact");
        if (!isEmbeddingAvailable()) {
            return;
        }
        String factId = fact.id();
        if (inFlightFactIds.size() >= MAX_IN_FLIGHT_IDS && !inFlightFactIds.contains(factId)) {
            logger.w(TAG, "Embedding queue saturated; dropping fact id=" + factId);
            return;
        }
        if (!inFlightFactIds.add(factId)) {
            return;
        }
        start();
        factStates.put(factId, EmbeddingState.PENDING);
        if (!queue.offer(new WorkItem(ItemKind.FACT, factId, buildEmbeddingText(fact), null))) {
            inFlightFactIds.remove(factId);
        }
    }

    public void enqueueFactId(@NonNull String factId) {
        if (inFlightFactIds.contains(factId) || !isEmbeddingAvailable()) {
            return;
        }
        MemoryFact fact = store.loadFact(factId);
        if (fact != null) {
            enqueueFact(fact);
        }
    }

    /**
     * O(1) 去重投递情景向量化任务（绝不在常规入队路径执行全表扫描）。
     */
    public void enqueueEpisode(@NonNull MemoryEpisode episode) {
        Objects.requireNonNull(episode, "episode");
        if (!isEmbeddingAvailable() || episode.content().isBlank()) {
            return;
        }
        String episodeId = episode.id();
        if (inFlightEpisodeIds.size() >= MAX_IN_FLIGHT_IDS && !inFlightEpisodeIds.contains(episodeId)) {
            return;
        }
        if (!inFlightEpisodeIds.add(episodeId)) {
            return;
        }
        start();
        if (!queue.offer(new WorkItem(ItemKind.EPISODE, episodeId, episode.content().trim(), null))) {
            inFlightEpisodeIds.remove(episodeId);
        }
    }

    /**
     * 检查当前激活的 {@code (embeddingModelId, embeddingDimensions)} 是否与已有事实一致；
     * 仅在启动、重启用、切换模型或显式调用时运行。若维度尚未探测完成（0），则等待首次成功探测后再判定。
     */
    public synchronized int checkModelVersionAndReindexIfStale() {
        EmbeddingPort port = this.embeddingPort;
        if (port == null || !port.isConfigured()) {
            return 0;
        }
        String currentModel = port.activeModelId();
        int currentDim = port.dimensions();
        boolean modelIdChanged = !Objects.equals(lastObservedModelId, currentModel);

        if (currentDim <= 0) {
            if (modelIdChanged) {
                clearEpisodeVectorCache();
                lastObservedModelId = currentModel;
                lastObservedDimensions = 0;
            }
            return 0;
        }

        boolean spaceChanged = modelIdChanged || lastObservedDimensions != currentDim;
        int priorDimensions = lastObservedDimensions;
        String priorModel = lastObservedModelId;
        if (spaceChanged) {
            clearEpisodeVectorCache();
        }

        stalenessScanCount.incrementAndGet();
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
                if (fact.embeddingCopy() != null) {
                    // 立即剥离过期模型向量，确保重建完成前绝不会与当前模型查询向量混算余弦相似度
                    MemoryFact cleared = fact.withEmbedding(null, null, 0, clock.nowMs());
                    store.upsertFact(cleared);
                }
                factStates.put(fact.id(), EmbeddingState.STALE);
                enqueueFact(fact);
                staleCount++;
            } else {
                factStates.put(fact.id(), EmbeddingState.FRESH);
            }
        }

        if (staleCount > 0 && spaceChanged && priorDimensions > 0) {
            staleReindexTriggers.incrementAndGet();
            logger.i(TAG, "Embedding space changed (" + priorModel + "/" + priorDimensions
                    + " -> " + currentModel + "/" + currentDim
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

    /** 遗忘单条事实时同步清理向量状态表，防止长生命周期运行产生内存滞留。 */
    public void forgetFactState(@NonNull String factId) {
        Objects.requireNonNull(factId, "factId");
        factStates.remove(factId);
        inFlightFactIds.remove(factId);
    }

    /** 批量遗忘事实时同步清理向量状态表。 */
    public void forgetFactStates(@NonNull Collection<String> factIds) {
        Objects.requireNonNull(factIds, "factIds");
        for (String id : factIds) {
            if (id != null) {
                factStates.remove(id);
                inFlightFactIds.remove(id);
            }
        }
    }

    /** 全量清空记忆时同步清理事实状态表与情景向量缓存。 */
    public void clearFactStates() {
        factStates.clear();
        clearEpisodeVectorCache();
    }

    @Nullable
    public float[] episodeEmbeddingCopy(@NonNull String episodeId) {
        EmbeddingPort port = this.embeddingPort;
        if (port == null || !port.isConfigured()) {
            return null;
        }
        CachedEpisodeVector cached;
        synchronized (episodeVectorLru) {
            cached = episodeVectorLru.get(episodeId);
        }
        if (cached == null || cached.vector().length == 0) {
            return null;
        }
        int expectedDim = port.dimensions();
        if (expectedDim > 0 && cached.vector().length != expectedDim) {
            return null;
        }
        String activeModel = port.activeModelId();
        if (activeModel != null && !activeModel.equals(cached.modelId())) {
            return null;
        }
        return cached.vector().clone();
    }

    public int cachedEpisodeVectorCount() {
        synchronized (episodeVectorLru) {
            return episodeVectorLru.size();
        }
    }

    public int inFlightFactCount() {
        return inFlightFactIds.size();
    }

    public int inFlightEpisodeCount() {
        return inFlightEpisodeIds.size();
    }

    public int processedBatchCount() {
        return processedBatches.get();
    }

    public int staleReindexCount() {
        return staleReindexTriggers.get();
    }

    public int stalenessScanCount() {
        return stalenessScanCount.get();
    }

    public synchronized void shutdown() {
        running.set(false);
        if (workerThread != null) {
            workerThread.interrupt();
            workerThread = null;
        }
        WorkItem pending;
        while ((pending = queue.poll()) != null) {
            releaseInFlight(pending);
            if (pending.barrier() != null) {
                pending.barrier().countDown();
            }
        }
        inFlightFactIds.clear();
        inFlightEpisodeIds.clear();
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
                    try {
                        processBatch(drained);
                    } finally {
                        for (WorkItem item : drained) {
                            releaseInFlight(item);
                        }
                    }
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

    private void releaseInFlight(@NonNull WorkItem item) {
        if (item.kind() == ItemKind.FACT) {
            inFlightFactIds.remove(item.id());
        } else if (item.kind() == ItemKind.EPISODE) {
            inFlightEpisodeIds.remove(item.id());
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
        if (port == null || !port.isConfigured()) {
            return;
        }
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
        int declaredDimBefore = port.dimensions();

        try {
            CompletableFuture<List<float[]>> future = port.embedBatch(texts);
            List<float[]> vectors = future.get(EMBED_TIMEOUT_MS, TimeUnit.MILLISECONDS);
            if (vectors == null || vectors.size() != items.size()) {
                logger.w(TAG, "Embedding batch size mismatch: expected=" + items.size()
                        + " actual=" + (vectors == null ? -1 : vectors.size()));
                markFailed(items);
                return;
            }
            if (!Objects.equals(modelId, port.activeModelId())) {
                logger.w(TAG, "Embedding model switched mid-batch; discarding stale batch results");
                markStale(items);
                return;
            }
            int declaredDimAfter = port.dimensions();
            if (declaredDimBefore > 0 && declaredDimAfter > 0 && declaredDimBefore != declaredDimAfter) {
                logger.w(TAG, "Embedding dimensions changed mid-batch; discarding stale batch results");
                markStale(items);
                return;
            }

            int expectedDim = declaredDimAfter > 0 ? declaredDimAfter : inferFirstValidDim(vectors);
            if (expectedDim <= 0) {
                logger.w(TAG, "Embedding batch returned empty vector dimensions");
                markFailed(items);
                return;
            }

            long now = clock.nowMs();
            boolean firstProbeOrChangedSpace = lastObservedDimensions != expectedDim
                    || !Objects.equals(lastObservedModelId, modelId);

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
                    putEpisodeVector(item.id(), modelId, vec);
                }
            }
            processedBatches.incrementAndGet();

            if (firstProbeOrChangedSpace) {
                boolean hadPriorSpace = lastObservedDimensions > 0;
                if (hadPriorSpace) {
                    checkModelVersionAndReindexIfStale();
                } else {
                    lastObservedModelId = modelId;
                    lastObservedDimensions = expectedDim;
                }
            }
        } catch (Exception ex) {
            logger.e(TAG, "Failed to embed batch size=" + items.size(), ex);
            markFailed(items);
        }
    }

    private void putEpisodeVector(@NonNull String episodeId, @Nullable String modelId, @NonNull float[] vec) {
        synchronized (episodeVectorLru) {
            episodeVectorLru.put(episodeId, new CachedEpisodeVector(modelId, vec.clone()));
        }
    }

    private void clearEpisodeVectorCache() {
        synchronized (episodeVectorLru) {
            episodeVectorLru.clear();
        }
    }

    private static int inferFirstValidDim(@NonNull List<float[]> vectors) {
        for (float[] vec : vectors) {
            if (vec != null && vec.length > 0) {
                return vec.length;
            }
        }
        return 0;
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
