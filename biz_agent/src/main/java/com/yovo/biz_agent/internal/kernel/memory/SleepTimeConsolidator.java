package com.yovo.biz_agent.internal.kernel.memory;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.kernel.security.SecretRedactor;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.MemoryService;
import com.yovo.biz_agent.internal.port.MemoryStore;
import com.yovo.biz_agent.model.memory.BiTemporalSpan;
import com.yovo.biz_agent.model.memory.CoreMemoryBlock;
import com.yovo.biz_agent.model.memory.FactLifecycleState;
import com.yovo.biz_agent.model.memory.KnowledgeRelation;
import com.yovo.biz_agent.model.memory.MemoryCategory;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.memory.MemoryFact;
import com.yovo.biz_agent.model.memory.MemoryScope;
import com.yovo.biz_agent.model.memory.MemoryStatus;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;

/**
 * Sleep-Time 异步潜意识记忆巩固引擎（Letta Sleep-Time Compute + Zep 双时态巩固）：
 * <p>严格遵循 6 态有限状态机：
 * {@code DORMANT -> SCHEDULED -> EXTRACTING -> RESOLVING -> EMBEDDING -> CORE_SYNCING -> DORMANT}。</p>
 * <ul>
 *   <li><b>主动让路（Zero Main-Turn Preemption）</b>：收到 {@link #onUserActivityResumed()} 立即取消挂起的
 *       {@code SCHEDULED} 任务或中止非原子阶段，确保零抢占主对话延迟；</li>
 *   <li><b>LLM 抽取 + 离线平滑降级</b>：支持注入轻量 {@link ConsolidationLlmInvoker}，当未配置或离线时自动降级至
 *       {@link RuleBasedMemoryExtractor}；</li>
 *   <li><b>事务安全水位线</b>：仅在事实冲突消解、向量排队与核心记忆块同步全部成功落盘后才推进巩固水位线，
 *       发生任何错误或主动让路时绝不推进水位线。</li>
 * </ul>
 */
public final class SleepTimeConsolidator implements AutoCloseable {

    private static final String TAG = "SleepTimeConsolidator";
    private static final long DEFAULT_IDLE_TRIGGER_MS = 180_000L;
    private static final int DEFAULT_UNCONSOLIDATED_THRESHOLD = 10;
    private static final int DEFAULT_MAX_EPISODES_PER_RUN = 50;
    private static final double CORE_SYNC_CONFIDENCE_THRESHOLD = 0.80;
    private static final int CORE_BLOCK_MAX_CHARS = 1_600;
    private static final long EMBED_AWAIT_TIMEOUT_MS = 3_000L;

    /**
     * 供 LLM 巩固抽取调用方（如主运行时网关）复用的唯一 JSON 输出契约规范，确保抽取端与解析端严格一致。
     */
    public static final String EXTRACTION_JSON_SCHEMA_PROMPT =
            "You are the Sleep-Time Memory Consolidator for a Personal AI Companion.\n"
                    + "Distill high-value, durable personal memories from recent conversations and non-sensitive visual scene episodes.\n\n"
                    + "Strict Rules:\n"
                    + "1. Canonical English Storage: Write all subjects, predicates, objectValues, content, titles, and coreUpdates in clear, canonical English.\n"
                    + "2. Necessary Native Terms: Preserve native proper nouns, personal names, specific dish/place/brand names, or short verbatim quotes in parentheses or quotes only when translation would lose meaning (e.g., `User prefers iced oat milk latte (燕麦拿铁) with less ice`).\n"
                    + "3. Aggressive Noise Filtering: Discard routine visual logs (e.g., staring at a desk or walking down a hallway), temporary small talk, and transient states.\n"
                    + "4. Privacy Filtering: Never store passwords, verification codes, financial credentials, sensitive ID numbers, or any episode marked privacy_sensitive=true.\n"
                    + "5. Bi-Temporal Updates: When a new fact contradicts an older preference or state, emit the updated fact clearly so the conflict resolver can supersede the old record.\n\n"
                    + "Return ONLY a valid JSON object matching this exact schema (no markdown fences or extra explanation):\n"
                    + "{\"facts\":[{\"subject\":\"user\",\"predicate\":\"prefers_coffee_order\",\"objectValue\":\"iced oat milk latte (燕麦拿铁), less ice\","
                    + "\"content\":\"User prefers iced oat milk latte (燕麦拿铁) with less ice.\",\"title\":\"Coffee Preference\","
                    + "\"category\":\"PROFILE|FACT|PREFERENCE|PROCEDURAL|EVENT\",\"kind\":\"SEMANTIC|PROCEDURAL|PREFERENCE\","
                    + "\"confidence\":0.88,\"importance\":0.75,\"tags\":[\"food\",\"coffee\"],\"links\":[],\"sourceEpisodeIds\":[]}],"
                    + "\"relations\":[{\"from\":\"user\",\"relation\":\"PREFERS\",\"to\":\"iced oat milk latte\",\"confidence\":0.88}],"
                    + "\"coreUpdates\":{\"USER\":[\"Concise durable profile bullet in English\"],\"ACTIVE_CONTEXT\":[\"Active project, goal, or near-term focus in English\"]}}";

    /** Sleep-Time 6 态有限状态机枚举。 */
    public enum ConsolidationState {
        DORMANT,
        SCHEDULED,
        EXTRACTING,
        RESOLVING,
        EMBEDDING,
        CORE_SYNCING
    }

    /** 轻量可注入 LLM 结构化抽取端口（隔离具体模型网关，离线或未配置时可平滑降级）。 */
    public interface ConsolidationLlmInvoker {
        boolean isAvailable();

        @NonNull
        String extractJson(@NonNull List<MemoryEpisode> episodes, @NonNull String existingCoreContext) throws Exception;
    }

    public record ConsolidationReport(
            boolean succeeded,
            boolean yieldedToUser,
            boolean usedFallbackExtractor,
            int episodesProcessed,
            int factsCommitted,
            int factsSuperseded,
            int factsMerged,
            int factsRejected,
            int coreBlocksUpdated,
            boolean watermarkAdvanced,
            @NonNull String reason) {
    }

    private final MemoryStore store;
    private final BiTemporalConflictResolver conflictResolver;
    @Nullable
    private final AsyncEmbeddingWorker embeddingWorker;
    @Nullable
    private final ConsolidationLlmInvoker llmInvoker;
    private final AgentClock clock;
    private final AgentLogger logger;
    private final ScheduledExecutorService scheduler;
    private final Executor workExecutor;
    private final boolean ownsScheduler;
    private final long idleTriggerMs;
    private final int unconsolidatedThreshold;
    private final int maxEpisodesPerRun;

    private final Object fsmLock = new Object();
    private volatile ConsolidationState state = ConsolidationState.DORMANT;
    private final AtomicBoolean yieldRequested = new AtomicBoolean(false);
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private final AtomicLong lastActivityAtMs = new AtomicLong(0L);
    private final AtomicLong lastWatermarkTimestampMs = new AtomicLong(0L);
    private final AtomicInteger recordedPendingEstimate = new AtomicInteger(0);
    private final AtomicLong scheduleToken = new AtomicLong(0L);
    private final CopyOnWriteArrayList<BiConsumer<ConsolidationState, ConsolidationState>> stateListeners =
            new CopyOnWriteArrayList<>();
    @Nullable
    private ScheduledFuture<?> pendingSchedule;

    public SleepTimeConsolidator(
            @NonNull MemoryStore store,
            @NonNull BiTemporalConflictResolver conflictResolver,
            @Nullable AsyncEmbeddingWorker embeddingWorker,
            @Nullable ConsolidationLlmInvoker llmInvoker,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger) {
        this(store, conflictResolver, embeddingWorker, llmInvoker, clock, logger,
                null, null, DEFAULT_IDLE_TRIGGER_MS, DEFAULT_UNCONSOLIDATED_THRESHOLD, DEFAULT_MAX_EPISODES_PER_RUN);
    }

    public SleepTimeConsolidator(
            @NonNull MemoryStore store,
            @NonNull BiTemporalConflictResolver conflictResolver,
            @Nullable AsyncEmbeddingWorker embeddingWorker,
            @Nullable ConsolidationLlmInvoker llmInvoker,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @Nullable ScheduledExecutorService scheduler,
            long idleTriggerMs,
            int unconsolidatedThreshold,
            int maxEpisodesPerRun) {
        this(store, conflictResolver, embeddingWorker, llmInvoker, clock, logger,
                scheduler, null, idleTriggerMs, unconsolidatedThreshold, maxEpisodesPerRun);
    }

    /**
     * 支持物理分离定时派发器 {@code scheduler}（轻量只投递）与阻塞工作泳道 {@code workExecutor}
     * （承载 LLM 抽取、冲突消解与向量刷新），彻底杜绝 20s 阻塞巩固饿死公共 {@code timerExecutor}。
     */
    public SleepTimeConsolidator(
            @NonNull MemoryStore store,
            @NonNull BiTemporalConflictResolver conflictResolver,
            @Nullable AsyncEmbeddingWorker embeddingWorker,
            @Nullable ConsolidationLlmInvoker llmInvoker,
            @NonNull AgentClock clock,
            @NonNull AgentLogger logger,
            @Nullable ScheduledExecutorService scheduler,
            @Nullable Executor workExecutor,
            long idleTriggerMs,
            int unconsolidatedThreshold,
            int maxEpisodesPerRun) {
        this.store = Objects.requireNonNull(store, "store");
        this.conflictResolver = Objects.requireNonNull(conflictResolver, "conflictResolver");
        this.embeddingWorker = embeddingWorker;
        this.llmInvoker = llmInvoker;
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = Objects.requireNonNull(logger, "logger");
        if (scheduler != null) {
            this.scheduler = scheduler;
            this.ownsScheduler = false;
        } else {
            this.scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "yo-sleep-time-consolidator");
                t.setDaemon(true);
                t.setPriority(Math.max(Thread.MIN_PRIORITY, Thread.NORM_PRIORITY - 2));
                return t;
            });
            this.ownsScheduler = true;
        }
        this.workExecutor = workExecutor != null ? workExecutor : this.scheduler;
        this.idleTriggerMs = Math.max(0L, idleTriggerMs);
        this.unconsolidatedThreshold = Math.max(1, unconsolidatedThreshold);
        this.maxEpisodesPerRun = Math.max(1, maxEpisodesPerRun);
        this.lastActivityAtMs.set(clock.nowMs());
        if (store instanceof BiTemporalFactStore biStore) {
            long persisted = biStore.loadConsolidationWatermarkMs();
            if (persisted > 0L) {
                this.lastWatermarkTimestampMs.set(persisted);
            }
        }
    }

    @NonNull
    public ConsolidationState currentState() {
        return state;
    }

    public long lastActivityAtMs() {
        return lastActivityAtMs.get();
    }

    public long idleDurationMs() {
        return Math.max(0L, clock.nowMs() - lastActivityAtMs.get());
    }

    public long lastWatermarkTimestampMs() {
        return lastWatermarkTimestampMs.get();
    }

    /**
     * 活动节拍钩子：记录最新活跃时间与待巩固估算量；
     * 若处于 {@code DORMANT} 或 {@code SCHEDULED}，积压达阈值时立即重调度执行，否则按空闲阈值顺延等待。
     */
    public void onActivityRecorded() {
        lastActivityAtMs.set(clock.nowMs());
        int estimate = recordedPendingEstimate.incrementAndGet();
        synchronized (fsmLock) {
            if (state != ConsolidationState.DORMANT && state != ConsolidationState.SCHEDULED) {
                return;
            }
        }
        List<MemoryEpisode> pending = store.listUnconsolidatedEpisodes(unconsolidatedThreshold);
        if (pending.isEmpty()) {
            recordedPendingEstimate.set(0);
            synchronized (fsmLock) {
                if (state == ConsolidationState.SCHEDULED) {
                    cancelPendingScheduleLocked();
                    transitionLocked(ConsolidationState.DORMANT);
                }
            }
            return;
        }
        if (pending.size() >= unconsolidatedThreshold || estimate >= unconsolidatedThreshold) {
            rescheduleAfterDelay(0L);
        } else if (idleTriggerMs > 0L) {
            rescheduleAfterDelay(idleTriggerMs);
        }
    }

    public void addStateListener(@NonNull BiConsumer<ConsolidationState, ConsolidationState> listener) {
        stateListeners.add(Objects.requireNonNull(listener, "listener"));
    }

    public void removeStateListener(@NonNull BiConsumer<ConsolidationState, ConsolidationState> listener) {
        stateListeners.remove(listener);
    }

    /**
     * 主动让路机制：用户恢复语音或文本交互时立即调用。
     * <ul>
     *   <li>若处于 {@code SCHEDULED}：立即取消定时任务并退回 {@code DORMANT}；</li>
     *   <li>若处于执行中阶段：置位协作让路标志，在非原子边界安全中止并退回 {@code DORMANT}，绝不推进水位线。</li>
     * </ul>
     */
    public void onUserActivityResumed() {
        lastActivityAtMs.set(clock.nowMs());
        yieldRequested.set(true);
        synchronized (fsmLock) {
            cancelPendingScheduleLocked();
            if (state == ConsolidationState.SCHEDULED) {
                transitionLocked(ConsolidationState.DORMANT);
            }
        }
    }

    /** 判断是否满足空闲或积压阈值，若满足则调度进入 {@code SCHEDULED}。 */
    public boolean scheduleIfEligible(long idleDurationMs, long delayMs) {
        List<MemoryEpisode> pending = store.listUnconsolidatedEpisodes(unconsolidatedThreshold);
        if (pending.isEmpty()) {
            return false;
        }
        if (idleDurationMs < idleTriggerMs && pending.size() < unconsolidatedThreshold) {
            return false;
        }
        return scheduleAfterDelay(delayMs) != null;
    }

    /** 延迟调度一次 Sleep-Time 巩固（{@code DORMANT -> SCHEDULED}）。 */
    @Nullable
    public CompletableFuture<ConsolidationReport> scheduleAfterDelay(long delayMs) {
        CompletableFuture<ConsolidationReport> future = new CompletableFuture<>();
        synchronized (fsmLock) {
            if (state != ConsolidationState.DORMANT) {
                return null;
            }
            yieldRequested.set(false);
            transitionLocked(ConsolidationState.SCHEDULED);
            pendingSchedule = createScheduledTaskLocked(delayMs, future);
        }
        return future;
    }

    private void rescheduleAfterDelay(long delayMs) {
        synchronized (fsmLock) {
            if (state != ConsolidationState.DORMANT && state != ConsolidationState.SCHEDULED) {
                return;
            }
            cancelPendingScheduleLocked();
            yieldRequested.set(false);
            if (state == ConsolidationState.DORMANT) {
                transitionLocked(ConsolidationState.SCHEDULED);
            }
            pendingSchedule = createScheduledTaskLocked(delayMs, new CompletableFuture<>());
        }
    }

    private void cancelPendingScheduleLocked() {
        scheduleToken.incrementAndGet();
        if (pendingSchedule != null) {
            pendingSchedule.cancel(false);
            pendingSchedule = null;
        }
    }

    @NonNull
    private ScheduledFuture<?> createScheduledTaskLocked(
            long delayMs,
            @NonNull CompletableFuture<ConsolidationReport> future) {
        long taskToken = scheduleToken.incrementAndGet();
        return scheduler.schedule(() -> {
            synchronized (fsmLock) {
                if (scheduleToken.get() != taskToken) {
                    future.complete(yieldedReport("superseded_by_reschedule"));
                    return;
                }
                pendingSchedule = null;
                if (state != ConsolidationState.SCHEDULED || yieldRequested.get()) {
                    if (state == ConsolidationState.SCHEDULED) {
                        transitionLocked(ConsolidationState.DORMANT);
                    }
                    future.complete(yieldedReport("yielded_before_extracting"));
                    return;
                }
            }
            if (workExecutor == scheduler) {
                ConsolidationReport report = executeFromScheduled();
                future.complete(report);
                return;
            }
            try {
                workExecutor.execute(() -> {
                    try {
                        ConsolidationReport report = executeFromScheduled();
                        future.complete(report);
                    } catch (Throwable t) {
                        transitionToDormant();
                        future.completeExceptionally(t);
                    }
                });
            } catch (RuntimeException ex) {
                logger.w(TAG, "Sleep-Time workExecutor rejected consolidation task: " + ex.getMessage());
                transitionToDormant();
                future.complete(failedReport(false, 0, "work_executor_rejected:" + ex.getMessage()));
            }
        }, Math.max(0L, delayMs), TimeUnit.MILLISECONDS);
    }

    /** 立即在后台低优先级泳道触发一次完整巩固（可抢占挂起的空闲延迟调度）。 */
    @Nullable
    public CompletableFuture<ConsolidationReport> triggerAsyncNow() {
        CompletableFuture<ConsolidationReport> future = new CompletableFuture<>();
        synchronized (fsmLock) {
            if (closed.get() || (state != ConsolidationState.DORMANT && state != ConsolidationState.SCHEDULED)) {
                return null;
            }
            cancelPendingScheduleLocked();
            yieldRequested.set(false);
            if (state == ConsolidationState.DORMANT) {
                transitionLocked(ConsolidationState.SCHEDULED);
            }
            pendingSchedule = createScheduledTaskLocked(0L, future);
        }
        return future;
    }

    /** 同步执行完整 6 态巩固（供 Workflow 节点与确定性单测调用，可抢占挂起的空闲延迟调度）。 */
    @NonNull
    public ConsolidationReport consolidateSynchronously() {
        synchronized (fsmLock) {
            if (closed.get()) {
                return failedReport(false, 0, "consolidator_closed");
            }
            if (state != ConsolidationState.DORMANT && state != ConsolidationState.SCHEDULED) {
                return new ConsolidationReport(
                        false, false, false, 0, 0, 0, 0, 0, 0, false,
                        "already_running_in_state:" + state.name());
            }
            if (state == ConsolidationState.SCHEDULED) {
                cancelPendingScheduleLocked();
            }
            yieldRequested.set(false);
            if (state == ConsolidationState.DORMANT) {
                transitionLocked(ConsolidationState.SCHEDULED);
            }
        }
        return executeFromScheduled();
    }

    @Override
    public void close() {
        closed.set(true);
        onUserActivityResumed();
        if (ownsScheduler) {
            scheduler.shutdownNow();
        }
    }

    @NonNull
    private ConsolidationReport executeFromScheduled() {
        if (isYielded()) {
            transitionToDormant();
            return yieldedReport("yielded_in_scheduled");
        }

        // Stage 1: EXTRACTING
        transitionTo(ConsolidationState.EXTRACTING);
        List<MemoryEpisode> episodes;
        try {
            episodes = store.listUnconsolidatedEpisodes(maxEpisodesPerRun);
        } catch (RuntimeException ex) {
            logger.e(TAG, "Failed to read unconsolidated episodes", ex);
            transitionToDormant();
            return failedReport(false, 0, "load_episodes_failed:" + ex.getMessage());
        }

        if (episodes.isEmpty()) {
            transitionToDormant();
            return new ConsolidationReport(true, false, false, 0, 0, 0, 0, 0, 0, false, "no_unconsolidated_episodes");
        }

        if (isYielded()) {
            transitionToDormant();
            return yieldedReport("yielded_during_extracting");
        }

        RuleBasedMemoryExtractor.ExtractionBatch batch;
        boolean usedFallback;
        long now = clock.nowMs();
        if (llmInvoker != null && llmInvoker.isAvailable()) {
            try {
                String coreContext = buildCoreContextSummary();
                String json = llmInvoker.extractJson(episodes, coreContext);
                if (isYielded()) {
                    transitionToDormant();
                    return yieldedReport("yielded_after_llm_extract");
                }
                batch = parseLlmExtractionJson(json, episodes, now);
                usedFallback = false;
            } catch (Exception ex) {
                if (shouldDegradeToRuleBased(ex)) {
                    logger.w(TAG, "Sleep-Time LLM extraction unavailable or schema mismatch; degrading to RuleBasedMemoryExtractor: "
                            + ex.getMessage());
                    batch = RuleBasedMemoryExtractor.extract(episodes, now);
                    usedFallback = true;
                } else {
                    logger.w(TAG, "Sleep-Time LLM extraction failed; aborting without advancing watermark: " + ex.getMessage());
                    transitionToDormant();
                    return failedReport(false, episodes.size(), "llm_extraction_failed:" + ex.getMessage());
                }
            }
        } else {
            batch = RuleBasedMemoryExtractor.extract(episodes, now);
            usedFallback = true;
        }

        if (isYielded()) {
            transitionToDormant();
            return yieldedReport("yielded_before_resolving");
        }

        // Stage 2: RESOLVING
        transitionTo(ConsolidationState.RESOLVING);
        int committed = 0;
        int superseded = 0;
        int merged = 0;
        int rejected = 0;
        List<MemoryFact> committedFacts = new ArrayList<>();
        try {
            for (MemoryFact candidate : batch.candidateFacts()) {
                if (isYielded()) {
                    transitionToDormant();
                    return yieldedReport("yielded_during_resolving");
                }
                BiTemporalConflictResolver.ResolutionResult res = conflictResolver.resolveAndCommit(candidate);
                switch (res.outcome()) {
                    case ACTIVATED -> {
                        committed++;
                        if (res.committedFact() != null) {
                            committedFacts.add(res.committedFact());
                        }
                    }
                    case SUPERSEDED_EXISTING -> {
                        committed++;
                        superseded += res.supersededFactIds().size();
                        if (res.committedFact() != null) {
                            committedFacts.add(res.committedFact());
                        }
                    }
                    case MERGED_INTO_EXISTING -> {
                        merged++;
                        if (res.committedFact() != null) {
                            committedFacts.add(res.committedFact());
                        }
                    }
                    case REJECTED -> rejected++;
                }
            }
            for (KnowledgeRelation relation : batch.relations()) {
                if (isYielded()) {
                    transitionToDormant();
                    return yieldedReport("yielded_during_relation_sync");
                }
                KnowledgeRelation safeRelation = BiTemporalConflictResolver.sanitizeRelation(relation);
                if (safeRelation == null) {
                    rejected++;
                    continue;
                }
                store.upsertRelation(safeRelation);
            }
        } catch (RuntimeException ex) {
            logger.e(TAG, "Resolving stage failed; watermark NOT advanced", ex);
            transitionToDormant();
            return failedReport(usedFallback, episodes.size(), "resolving_failed:" + ex.getMessage());
        }

        if (isYielded()) {
            transitionToDormant();
            return yieldedReport("yielded_before_embedding");
        }

        // Stage 3: EMBEDDING
        transitionTo(ConsolidationState.EMBEDDING);
        try {
            if (embeddingWorker != null && embeddingWorker.isEmbeddingAvailable()) {
                embeddingWorker.checkModelVersionAndReindexIfStale();
                for (MemoryFact fact : committedFacts) {
                    if (isYielded()) {
                        transitionToDormant();
                        return yieldedReport("yielded_during_embedding");
                    }
                    embeddingWorker.enqueueFact(fact);
                }
                if (!committedFacts.isEmpty()) {
                    embeddingWorker.flushAndAwait(EMBED_AWAIT_TIMEOUT_MS);
                }
            }
        } catch (RuntimeException ex) {
            logger.w(TAG, "Embedding stage encountered non-fatal error: " + ex.getMessage());
        }

        if (isYielded()) {
            transitionToDormant();
            return yieldedReport("yielded_before_core_sync");
        }

        // Stage 4: CORE_SYNCING + Watermark Commit
        transitionTo(ConsolidationState.CORE_SYNCING);
        int coreBlocksUpdated = 0;
        try {
            coreBlocksUpdated = syncCoreBlocks(batch, committedFacts);
            if (isYielded()) {
                transitionToDormant();
                return yieldedReport("yielded_before_watermark_commit");
            }
            List<String> processedIds = new ArrayList<>(episodes.size());
            long batchMaxTs = lastWatermarkTimestampMs.get();
            for (MemoryEpisode ep : episodes) {
                processedIds.add(ep.id());
                if (ep.createdAtMs() > batchMaxTs) {
                    batchMaxTs = ep.createdAtMs();
                }
            }
            store.markEpisodesConsolidated(processedIds);
            advanceWatermarkMonotonically(batchMaxTs);
            recordedPendingEstimate.updateAndGet(val -> Math.max(0, val - processedIds.size()));
            store.compact(clock.nowMs());
        } catch (RuntimeException ex) {
            logger.e(TAG, "Core sync or watermark commit failed; watermark NOT advanced", ex);
            transitionToDormant();
            return failedReport(usedFallback, episodes.size(), "core_sync_failed:" + ex.getMessage());
        }

        transitionToDormant();
        return new ConsolidationReport(
                true,
                false,
                usedFallback,
                episodes.size(),
                committed,
                superseded,
                merged,
                rejected,
                coreBlocksUpdated,
                true,
                "consolidated");
    }

    private int syncCoreBlocks(
            @NonNull RuleBasedMemoryExtractor.ExtractionBatch batch,
            @NonNull List<MemoryFact> committedFacts) {
        Map<String, List<String>> additionsByKey = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : batch.coreBlockAdditions().entrySet()) {
            String key = normalizeCoreKey(entry.getKey());
            if (key != null && !entry.getValue().isEmpty()) {
                additionsByKey.computeIfAbsent(key, k -> new ArrayList<>()).addAll(entry.getValue());
            }
        }
        // 高置信度画像与程序性习惯自动同步至 USER，活跃项目/事件同步至 ACTIVE_CONTEXT
        for (MemoryFact fact : committedFacts) {
            if (fact.confidence() < CORE_SYNC_CONFIDENCE_THRESHOLD) {
                continue;
            }
            if (fact.category() == MemoryCategory.PROFILE
                    || fact.category() == MemoryCategory.PROCEDURAL) {
                String summary = fact.hasTriple()
                        ? fact.predicate() + ": " + fact.objectValue()
                        : fact.content();
                additionsByKey.computeIfAbsent(MemoryService.CORE_KEY_USER, k -> new ArrayList<>())
                        .add(summary);
            } else if (fact.category() == MemoryCategory.EVENT
                    && "active_project".equalsIgnoreCase(fact.predicate())) {
                additionsByKey.computeIfAbsent(MemoryService.CORE_KEY_ACTIVE_CONTEXT, k -> new ArrayList<>())
                        .add(fact.objectValue());
            }
        }

        int updatedBlocks = 0;
        long now = clock.nowMs();
        for (Map.Entry<String, List<String>> entry : additionsByKey.entrySet()) {
            String key = entry.getKey();
            CoreMemoryBlock existing = store.loadCoreBlock(key);
            String current = existing != null ? existing.content().trim() : "";
            int maxChars = existing != null ? existing.maxChars() : CORE_BLOCK_MAX_CHARS;
            StringBuilder sb = new StringBuilder(current);
            boolean modified = false;
            for (String rawLine : entry.getValue()) {
                String safeLine = SecretRedactor.redact(rawLine.trim());
                if (safeLine.isBlank() || sb.indexOf(safeLine) >= 0) {
                    continue;
                }
                if (sb.length() > 0) {
                    sb.append("\n- ");
                } else {
                    sb.append("- ");
                }
                sb.append(safeLine);
                modified = true;
            }
            if (modified) {
                String merged = sb.toString();
                if (merged.length() > maxChars) {
                    merged = merged.substring(merged.length() - maxChars);
                }
                store.saveCoreBlock(new CoreMemoryBlock(key, merged, maxChars, now));
                updatedBlocks++;
            }
        }
        return updatedBlocks;
    }

    @Nullable
    private static String normalizeCoreKey(@NonNull String rawKey) {
        String upper = rawKey.trim().toUpperCase(Locale.ROOT);
        if (MemoryService.CORE_KEY_USER.equals(upper)
                || MemoryService.CORE_KEY_ACTIVE_CONTEXT.equals(upper)) {
            return upper;
        }
        return null;
    }

    @NonNull
    private String buildCoreContextSummary() {
        StringBuilder sb = new StringBuilder();
        for (CoreMemoryBlock block : store.listCoreBlocks()) {
            sb.append('[').append(block.key()).append("]\n")
                    .append(block.content()).append("\n\n");
        }
        return sb.toString().trim();
    }

    @NonNull
    static RuleBasedMemoryExtractor.ExtractionBatch parseLlmExtractionJson(
            @NonNull String rawJson,
            @NonNull List<MemoryEpisode> episodes,
            long nowMs) throws JSONException {
        String cleaned = stripCodeFence(rawJson.trim());
        JSONObject root = new JSONObject(cleaned);
        if (!root.has("facts") && !root.has("relations") && !root.has("coreUpdates")) {
            throw new JSONException("Extraction JSON missing expected top-level keys (facts/relations/coreUpdates)");
        }
        String defaultEpisodeId = episodes.isEmpty() ? null : episodes.get(0).id();

        List<MemoryFact> facts = new ArrayList<>();
        JSONArray factsArr = root.optJSONArray("facts");
        if (factsArr != null) {
            for (int i = 0; i < factsArr.length(); i++) {
                JSONObject o = factsArr.getJSONObject(i);
                String content = o.optString("content", "").trim();
                if (content.isEmpty()) {
                    continue;
                }
                String title = o.optString("title", "").trim();
                if (title.isEmpty()) {
                    title = content.length() <= 32 ? content : content.substring(0, 32);
                }
                MemoryCategory category = parseCategoryOrKind(
                        o.optString("category", ""),
                        o.optString("kind", ""));
                String subject = o.optString("subject", "").trim();
                String predicate = o.optString("predicate", "").trim();
                String objectValue = o.optString("objectValue", o.optString("object_value", "")).trim();
                double confidence = o.optDouble("confidence", 0.85);
                double importance = o.optDouble("importance", 0.80);
                List<String> tags = readStringList(o.optJSONArray("tags"));
                List<String> links = readStringList(o.optJSONArray("links"));
                List<String> epIds = readStringList(o.optJSONArray("sourceEpisodeIds"));
                if (epIds.isEmpty() && defaultEpisodeId != null) {
                    epIds = List.of(defaultEpisodeId);
                }
                long validFrom = o.optLong("validFromMs", nowMs);
                String factId = "fact_llm_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
                facts.add(new MemoryFact(
                        factId,
                        MemoryScope.GLOBAL,
                        category,
                        title,
                        content,
                        tags,
                        links,
                        confidence,
                        importance,
                        0,
                        nowMs,
                        epIds.isEmpty() ? null : epIds.get(0),
                        null,
                        null,
                        MemoryStatus.ACTIVE,
                        nowMs,
                        nowMs,
                        subject,
                        predicate,
                        objectValue,
                        1,
                        BiTemporalSpan.activeFrom(validFrom, nowMs),
                        FactLifecycleState.CANDIDATE,
                        null,
                        0,
                        epIds));
            }
        }

        List<KnowledgeRelation> relations = new ArrayList<>();
        JSONArray relArr = root.optJSONArray("relations");
        if (relArr != null) {
            for (int i = 0; i < relArr.length(); i++) {
                JSONObject r = relArr.getJSONObject(i);
                String src = r.optString("source", r.optString("from", "")).trim();
                String rel = r.optString("relation", "").trim();
                String dst = r.optString("target", r.optString("to", "")).trim();
                if (!src.isEmpty() && !rel.isEmpty() && !dst.isEmpty()) {
                    relations.add(new KnowledgeRelation(
                            src, rel, dst, r.optDouble("confidence", 0.85), nowMs));
                }
            }
        }

        Map<String, List<String>> coreUpdates = new LinkedHashMap<>();
        JSONObject coreObj = root.optJSONObject("coreUpdates");
        if (coreObj != null) {
            for (String key : List.of(MemoryService.CORE_KEY_USER, MemoryService.CORE_KEY_ACTIVE_CONTEXT)) {
                JSONArray arr = coreObj.optJSONArray(key);
                if (arr != null) {
                    List<String> lines = readStringList(arr);
                    if (!lines.isEmpty()) {
                        coreUpdates.put(key, lines);
                    }
                } else {
                    String single = coreObj.optString(key, "").trim();
                    if (!single.isEmpty()) {
                        coreUpdates.put(key, List.of(single));
                    }
                }
            }
        }

        return new RuleBasedMemoryExtractor.ExtractionBatch(
                List.copyOf(facts), List.copyOf(relations), Map.copyOf(coreUpdates));
    }

    private static boolean shouldDegradeToRuleBased(@NonNull Exception ex) {
        if (ex instanceof JSONException
                || ex instanceof IOException
                || ex instanceof TimeoutException) {
            return true;
        }
        Throwable cause = ex.getCause();
        while (cause != null) {
            if (cause instanceof JSONException
                    || cause instanceof IOException
                    || cause instanceof TimeoutException) {
                return true;
            }
            cause = cause.getCause();
        }
        String msg = ex.getMessage();
        if (msg != null) {
            String lower = msg.toLowerCase(Locale.ROOT);
            return lower.contains("timeout")
                    || lower.contains("timed out")
                    || lower.contains("network")
                    || lower.contains("offline")
                    || lower.contains("unavailable")
                    || lower.contains("connection");
        }
        return false;
    }

    @NonNull
    private static MemoryCategory parseCategoryOrKind(@NonNull String rawCategory, @NonNull String rawKind) {
        if (!rawCategory.isBlank()) {
            return parseCategory(rawCategory);
        }
        String upperKind = rawKind.trim().toUpperCase(Locale.ROOT);
        return switch (upperKind) {
            case "PROCEDURAL" -> MemoryCategory.PROCEDURAL;
            case "PREFERENCE" -> MemoryCategory.PREFERENCE;
            case "PROFILE" -> MemoryCategory.PROFILE;
            case "EVENT" -> MemoryCategory.EVENT;
            default -> MemoryCategory.FACT;
        };
    }

    @NonNull
    private static String stripCodeFence(@NonNull String raw) {
        if (raw.startsWith("```")) {
            int firstNewline = raw.indexOf('\n');
            int lastFence = raw.lastIndexOf("```");
            if (firstNewline > 0 && lastFence > firstNewline) {
                return raw.substring(firstNewline + 1, lastFence).trim();
            }
        }
        return raw;
    }

    @NonNull
    private static MemoryCategory parseCategory(@NonNull String raw) {
        try {
            return MemoryCategory.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return MemoryCategory.FACT;
        }
    }

    @NonNull
    private static List<String> readStringList(@Nullable JSONArray arr) {
        if (arr == null || arr.length() == 0) {
            return List.of();
        }
        List<String> out = new ArrayList<>(arr.length());
        for (int i = 0; i < arr.length(); i++) {
            String s = arr.optString(i, "").trim();
            if (!s.isEmpty()) {
                out.add(s);
            }
        }
        return List.copyOf(out);
    }

    private void advanceWatermarkMonotonically(long candidateTsMs) {
        while (true) {
            long current = lastWatermarkTimestampMs.get();
            if (candidateTsMs <= current) {
                return;
            }
            if (lastWatermarkTimestampMs.compareAndSet(current, candidateTsMs)) {
                if (store instanceof BiTemporalFactStore biStore) {
                    biStore.saveConsolidationWatermarkMs(candidateTsMs);
                }
                return;
            }
        }
    }

    private boolean isYielded() {
        return yieldRequested.get();
    }

    private void transitionTo(@NonNull ConsolidationState next) {
        synchronized (fsmLock) {
            transitionLocked(next);
        }
    }

    private void transitionToDormant() {
        synchronized (fsmLock) {
            transitionLocked(ConsolidationState.DORMANT);
        }
    }

    private void transitionLocked(@NonNull ConsolidationState next) {
        ConsolidationState prev = this.state;
        if (prev == next) {
            return;
        }
        this.state = next;
        for (BiConsumer<ConsolidationState, ConsolidationState> listener : stateListeners) {
            try {
                listener.accept(prev, next);
            } catch (RuntimeException ex) {
                logger.w(TAG, "State listener threw exception: " + ex.getMessage());
            }
        }
    }

    @NonNull
    private static ConsolidationReport yieldedReport(@NonNull String reason) {
        return new ConsolidationReport(false, true, false, 0, 0, 0, 0, 0, 0, false, reason);
    }

    @NonNull
    private static ConsolidationReport failedReport(boolean usedFallback, int episodes, @NonNull String reason) {
        return new ConsolidationReport(false, false, usedFallback, episodes, 0, 0, 0, 0, 0, false, reason);
    }
}
