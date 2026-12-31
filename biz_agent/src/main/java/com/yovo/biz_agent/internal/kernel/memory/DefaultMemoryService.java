package com.yovo.biz_agent.internal.kernel.memory;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.kernel.security.SecretRedactor;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.EmbeddingPort;
import com.yovo.biz_agent.internal.port.MemoryService;
import com.yovo.biz_agent.internal.port.MemoryStore;
import com.yovo.biz_agent.model.memory.BiTemporalSpan;
import com.yovo.biz_agent.model.memory.CoreMemoryBlock;
import com.yovo.biz_agent.model.memory.FactLifecycleState;
import com.yovo.biz_agent.model.memory.MemoryBackendMode;
import com.yovo.biz_agent.model.memory.MemoryCategory;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.memory.MemoryFact;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryQuery;
import com.yovo.biz_agent.model.memory.MemoryScope;
import com.yovo.biz_agent.model.memory.MemoryStatus;

import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

/**
 * 统一记忆门面：包装任意 {@link MemoryStore}（DOCUMENT_VAULT / SQLITE_HYBRID / DISABLED），
 * 集成双时态冲突消解（{@link BiTemporalConflictResolver}）、异步实时向量化（{@link AsyncEmbeddingWorker}）、
 * 实时查询向量检索与无痕模式开关。
 */
public final class DefaultMemoryService implements MemoryService, AutoCloseable {

    private static final String TAG = "DefaultMemoryService";
    private static final long QUERY_EMBED_TIMEOUT_MS = 1_500L;

    private final MemoryStore store;
    private final HybridMemoryRetriever retriever;
    private final BiTemporalConflictResolver conflictResolver;
    private final AgentClock clock;
    private final AgentLogger logger;
    @Nullable
    private volatile EmbeddingPort embeddingPort;
    @Nullable
    private volatile AsyncEmbeddingWorker embeddingWorker;
    @Nullable
    private volatile SleepTimeConsolidator sleepTimeConsolidator;
    @Nullable
    private volatile String defaultSoulContent;
    private volatile boolean enabled;

    public DefaultMemoryService(
            @NonNull MemoryStore store,
            @NonNull AgentClock clock,
            boolean initialEnabled) {
        this(store, clock, initialEnabled, null, AgentLogger.SILENT);
    }

    public DefaultMemoryService(
            @NonNull MemoryStore store,
            @NonNull AgentClock clock,
            boolean initialEnabled,
            @Nullable EmbeddingPort embeddingPort,
            @Nullable AgentLogger logger) {
        this.store = Objects.requireNonNull(store, "store");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.logger = logger != null ? logger : AgentLogger.SILENT;
        this.retriever = new HybridMemoryRetriever(clock);
        this.conflictResolver = new BiTemporalConflictResolver(store, clock);
        this.enabled = initialEnabled && store.backendMode() != MemoryBackendMode.DISABLED;
        if (embeddingPort != null) {
            attachEmbeddingPort(embeddingPort);
        }
    }

    /** 运行时挂载或切换 EmbeddingPort（自动激活异步向量化并触发旧模型向量重建）。 */
    public synchronized void attachEmbeddingPort(@Nullable EmbeddingPort targetPort) {
        this.embeddingPort = targetPort;
        if (targetPort == null) {
            if (embeddingWorker != null) {
                embeddingWorker.updateEmbeddingPort(null);
            }
            return;
        }
        if (embeddingWorker == null) {
            embeddingWorker = new AsyncEmbeddingWorker(store, targetPort, clock, logger);
        } else {
            embeddingWorker.updateEmbeddingPort(targetPort);
        }
        if (isEnabled() && targetPort.isConfigured()) {
            embeddingWorker.checkModelVersionAndReindexIfStale();
        }
    }

    /** 挂载 Sleep-Time 巩固器以接收情景写入与活动节拍钩子。 */
    public void attachConsolidator(@Nullable SleepTimeConsolidator consolidator) {
        this.sleepTimeConsolidator = consolidator;
    }

    /** 记录用户/会话活动节拍并按策略触发 Sleep-Time 巩固调度。 */
    public void recordActivity() {
        SleepTimeConsolidator consolidator = this.sleepTimeConsolidator;
        if (isEnabled() && consolidator != null) {
            consolidator.onActivityRecorded();
        }
    }

    /** 检查当前空闲时长与未巩固积压是否达标，达标则安排 Sleep-Time 巩固。 */
    public boolean scheduleConsolidationIfEligible() {
        SleepTimeConsolidator consolidator = this.sleepTimeConsolidator;
        if (!isEnabled() || consolidator == null) {
            return false;
        }
        return consolidator.scheduleIfEligible(consolidator.idleDurationMs(), 0L);
    }

    @NonNull
    public MemoryStore underlyingStore() {
        return store;
    }

    @NonNull
    public BiTemporalConflictResolver conflictResolver() {
        return conflictResolver;
    }

    @Nullable
    public AsyncEmbeddingWorker embeddingWorker() {
        return embeddingWorker;
    }

    @NonNull
    @Override
    public MemoryBackendMode mode() {
        return store.backendMode();
    }

    @Override
    public boolean isEnabled() {
        return enabled && store.backendMode() != MemoryBackendMode.DISABLED;
    }

    @Override
    public synchronized void setEnabled(boolean enabled) {
        boolean wasEnabled = this.enabled;
        boolean nextEnabled = enabled && store.backendMode() != MemoryBackendMode.DISABLED;
        this.enabled = nextEnabled;
        if (!wasEnabled && nextEnabled) {
            String cachedSoul = this.defaultSoulContent;
            if (cachedSoul != null && !cachedSoul.isBlank()) {
                bootstrapCoreDefaults(cachedSoul);
            }
            AsyncEmbeddingWorker worker = this.embeddingWorker;
            EmbeddingPort port = this.embeddingPort;
            if (worker != null && port != null && port.isConfigured()) {
                worker.checkModelVersionAndReindexIfStale();
            }
        }
    }

    @NonNull
    @Override
    public String loadRules() {
        return isEnabled() ? store.loadRules() : "";
    }

    @Override
    public void saveRules(@NonNull String rulesMarkdown) {
        if (!isEnabled()) {
            return;
        }
        store.saveRules(SecretRedactor.redact(rulesMarkdown));
    }

    @NonNull
    @Override
    public List<CoreMemoryBlock> listCoreBlocks() {
        return isEnabled() ? store.listCoreBlocks() : List.of();
    }

    @Override
    public void updateCoreBlock(@NonNull String key, @NonNull String content, int maxChars) {
        if (!isEnabled()) {
            return;
        }
        String safe = SecretRedactor.redact(content);
        if (maxChars > 0 && safe.length() > maxChars) {
            safe = safe.substring(safe.length() - maxChars);
        }
        store.saveCoreBlock(new CoreMemoryBlock(key, safe, maxChars, clock.nowMs()));
    }

    @Override
    public void appendCoreBlock(@NonNull String key, @NonNull String addition, int maxChars) {
        if (!isEnabled() || addition.isBlank()) {
            return;
        }
        CoreMemoryBlock existing = store.loadCoreBlock(key);
        String base = existing != null && !existing.content().isBlank() ? existing.content().trim() : "";
        String safeAdd = SecretRedactor.redact(addition.trim());
        if (!base.isEmpty() && base.contains(safeAdd)) {
            return;
        }
        String merged = base.isEmpty() ? safeAdd : (base + "\n- " + safeAdd);
        int limit = maxChars > 0 ? maxChars : (existing != null ? existing.maxChars() : 1_600);
        if (merged.length() > limit) {
            merged = merged.substring(merged.length() - limit);
        }
        store.saveCoreBlock(new CoreMemoryBlock(key, merged, limit, clock.nowMs()));
    }

    public void bootstrapCoreDefaults(@NonNull String defaultSoulContent) {
        if (defaultSoulContent.isBlank()) {
            return;
        }
        this.defaultSoulContent = defaultSoulContent.trim();
        if (!isEnabled()) {
            return;
        }
        if (store.loadCoreBlock(CORE_KEY_SOUL) == null) {
            store.saveCoreBlock(new CoreMemoryBlock(
                    CORE_KEY_SOUL, SecretRedactor.redact(this.defaultSoulContent), 1_600, clock.nowMs()));
        }
        if (store.loadCoreBlock(CORE_KEY_USER) == null) {
            store.saveCoreBlock(new CoreMemoryBlock(
                    CORE_KEY_USER, "User preferences and context will be learned over time.", 1_600, clock.nowMs()));
        }
    }

    @Override
    public void recordEpisode(@NonNull MemoryEpisode episode) {
        if (!isEnabled()) {
            return;
        }
        MemoryEpisode safe = new MemoryEpisode(
                episode.id(), episode.sessionId(), episode.agentId(),
                episode.modality(), episode.role(),
                SecretRedactor.redact(episode.content()),
                episode.importance(), episode.consolidated(), episode.createdAtMs());
        store.appendEpisode(safe);
        AsyncEmbeddingWorker worker = this.embeddingWorker;
        if (worker != null && worker.isEmbeddingAvailable()) {
            worker.enqueueEpisode(safe);
        }
        SleepTimeConsolidator consolidator = this.sleepTimeConsolidator;
        if (consolidator != null) {
            consolidator.onActivityRecorded();
        }
    }

    /** 显式返回冲突消解结果的保存入口（供记忆工具精确区分提交与策略拦截）。 */
    @NonNull
    public BiTemporalConflictResolver.ResolutionResult saveFactChecked(
            @NonNull MemoryScope scope,
            @NonNull MemoryCategory category,
            @NonNull String title,
            @NonNull String content,
            @NonNull List<String> tags,
            @NonNull List<String> links,
            double importance,
            @Nullable String sourceEpisodeId) {
        return saveFactChecked(scope, category, title, content, tags, links, importance, sourceEpisodeId, "", "", "");
    }

    /** 显式返回冲突消解结果的保存入口（支持可选三元组字段）。 */
    @NonNull
    public BiTemporalConflictResolver.ResolutionResult saveFactChecked(
            @NonNull MemoryScope scope,
            @NonNull MemoryCategory category,
            @NonNull String title,
            @NonNull String content,
            @NonNull List<String> tags,
            @NonNull List<String> links,
            double importance,
            @Nullable String sourceEpisodeId,
            @NonNull String subject,
            @NonNull String predicate,
            @NonNull String objectValue) {
        long now = clock.nowMs();
        boolean hasTriple = !subject.isBlank() && !predicate.isBlank();
        MemoryFact candidate = new MemoryFact(
                "fact_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12),
                scope,
                category,
                title,
                content,
                tags,
                links,
                hasTriple ? 0.88 : 0.85,
                importance,
                0,
                now,
                sourceEpisodeId,
                null,
                null,
                MemoryStatus.ACTIVE,
                now,
                now,
                subject,
                predicate,
                objectValue,
                1,
                BiTemporalSpan.activeAt(now),
                FactLifecycleState.CANDIDATE,
                null,
                0,
                sourceEpisodeId != null && !sourceEpisodeId.isBlank() ? List.of(sourceEpisodeId) : List.of());
        return saveFactWithResolution(candidate);
    }

    @NonNull
    @Override
    public MemoryFact saveFact(
            @NonNull MemoryScope scope,
            @NonNull MemoryCategory category,
            @NonNull String title,
            @NonNull String content,
            @NonNull List<String> tags,
            @NonNull List<String> links,
            double importance,
            @Nullable String sourceEpisodeId) {
        long now = clock.nowMs();
        MemoryFact fallbackCandidate = new MemoryFact(
                "fact_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12),
                scope,
                category,
                SecretRedactor.redact(title),
                SecretRedactor.redact(content),
                tags,
                links,
                0.85,
                importance,
                0,
                now,
                sourceEpisodeId,
                null,
                null,
                MemoryStatus.ACTIVE,
                now,
                now,
                "",
                "",
                "",
                1,
                BiTemporalSpan.activeAt(now),
                FactLifecycleState.CANDIDATE,
                null,
                0,
                sourceEpisodeId != null && !sourceEpisodeId.isBlank() ? List.of(sourceEpisodeId) : List.of());
        if (!isEnabled()) {
            return fallbackCandidate;
        }
        BiTemporalConflictResolver.ResolutionResult result = saveFactChecked(
                scope, category, title, content, tags, links, importance, sourceEpisodeId);
        return result.committedFact() != null ? result.committedFact() : fallbackCandidate;
    }

    /** 通过双时态冲突消解管线提交候选事实，并在落盘后异步投递向量化队列。 */
    @NonNull
    public BiTemporalConflictResolver.ResolutionResult saveFactWithResolution(@NonNull MemoryFact candidate) {
        if (!isEnabled()) {
            return new BiTemporalConflictResolver.ResolutionResult(
                    BiTemporalConflictResolver.ResolutionOutcome.REJECTED,
                    null,
                    List.of(),
                    "memory_disabled");
        }
        BiTemporalConflictResolver.ResolutionResult result = conflictResolver.resolveAndCommit(candidate);
        if (result.isCommitted() && result.committedFact() != null) {
            enqueueEmbeddingIfNeeded(result.committedFact());
        }
        return result;
    }

    @NonNull
    @Override
    public List<MemoryHit> retrieve(@NonNull MemoryQuery query) {
        if (!isEnabled()) {
            return List.of();
        }
        MemoryQuery effectiveQuery = enrichQueryWithLiveEmbedding(query);
        return retriever.search(store, effectiveQuery);
    }

    /** 双时态时间点回溯检索便捷入口。 */
    @NonNull
    public List<MemoryHit> retrieveAsOf(@NonNull MemoryQuery query, long asOfTimestampMs) {
        return retrieve(query.withAsOfTimestampMs(asOfTimestampMs));
    }

    @NonNull
    @Override
    public List<MemoryEpisode> recentEpisodes(int limit) {
        if (!isEnabled()) {
            return List.of();
        }
        return store.listUnconsolidatedEpisodes(limit);
    }

    @Override
    public void upsertFact(@NonNull MemoryFact fact) {
        if (!isEnabled()) {
            return;
        }
        if (fact.lifecycleState() == FactLifecycleState.CANDIDATE
                || fact.lifecycleState() == FactLifecycleState.ACTIVE) {
            BiTemporalConflictResolver.ResolutionResult result = conflictResolver.resolveAndCommit(fact);
            if (result.isCommitted() && result.committedFact() != null) {
                enqueueEmbeddingIfNeeded(result.committedFact());
            }
            return;
        }
        MemoryFact safe = new MemoryFact(
                fact.id(), fact.scope(), fact.category(),
                SecretRedactor.redact(fact.title()),
                SecretRedactor.redact(fact.content()),
                fact.tags(), fact.links(),
                fact.confidence(), fact.importance(),
                fact.accessCount(), fact.lastAccessedAtMs(),
                fact.sourceEpisodeId(), fact.supersededById(),
                fact.embeddingCopy(), fact.status(),
                fact.createdAtMs(), fact.updatedAtMs(),
                SecretRedactor.redact(fact.subject()),
                SecretRedactor.redact(fact.predicate()),
                SecretRedactor.redact(fact.objectValue()),
                fact.evidenceCount(), fact.temporal(), fact.lifecycleState(),
                fact.embeddingModelId(), fact.embeddingDimensions(), fact.sourceEpisodeIds());
        store.upsertFact(safe);
    }

    /** Right-to-be-Forgotten 按主题/实体级联遗忘。 */
    @NonNull
    public BiTemporalConflictResolver.ForgetReport forgetByTopic(@NonNull String topic) {
        if (!isEnabled()) {
            return new BiTemporalConflictResolver.ForgetReport(0, 0, List.of());
        }
        BiTemporalConflictResolver.ForgetReport report = conflictResolver.forgetByTopic(topic);
        AsyncEmbeddingWorker worker = this.embeddingWorker;
        if (worker != null && !report.forgottenFactIds().isEmpty()) {
            worker.forgetFactStates(report.forgottenFactIds());
        }
        return report;
    }

    @Override
    public int forgetFactsByTopic(@NonNull String topic) {
        BiTemporalConflictResolver.ForgetReport report = forgetByTopic(topic);
        return report.forgottenFactCount() + report.removedRelationCount();
    }

    @NonNull
    @Override
    public String exportMarkdownReport() {
        StringBuilder sb = new StringBuilder();
        sb.append("# Memory Report (").append(store.backendMode().name()).append(")\n\n");
        if (!isEnabled()) {
            sb.append("_Memory is currently disabled._\n");
            return sb.toString();
        }
        List<MemoryFact> facts = store.listActiveFacts(null);
        sb.append("## Active Facts (").append(facts.size()).append(")\n");
        for (MemoryFact f : facts) {
            sb.append("- **").append(f.title()).append("** [").append(f.category().name())
                    .append("]: ").append(f.content());
            if (f.hasTriple()) {
                sb.append(" _(").append(f.subject()).append(" ")
                        .append(f.predicate()).append(" ")
                        .append(f.objectValue()).append(")_");
            }
            sb.append('\n');
        }
        return sb.toString();
    }

    @NonNull
    @Override
    public List<MemoryFact> listActiveFacts(@Nullable MemoryScope scope) {
        return isEnabled() ? store.listActiveFacts(scope) : List.of();
    }

    @Override
    public void deleteFact(@NonNull String factId) {
        deleteFactChecked(factId);
    }

    /** 显式返回目标事实是否存在并被成功删除，供工具向模型如实回报。 */
    public boolean deleteFactChecked(@NonNull String factId) {
        if (!isEnabled()) {
            return false;
        }
        boolean deleted = conflictResolver.forgetFact(factId);
        AsyncEmbeddingWorker worker = this.embeddingWorker;
        if (deleted && worker != null) {
            worker.forgetFactState(factId);
        }
        return deleted;
    }

    @Override
    public void compact() {
        if (!isEnabled()) {
            return;
        }
        store.compact(clock.nowMs());
    }

    @Override
    public void clearAll() {
        store.clearAll();
        AsyncEmbeddingWorker worker = this.embeddingWorker;
        if (worker != null) {
            worker.clearFactStates();
        }
    }

    public void shutdown() {
        AsyncEmbeddingWorker worker = this.embeddingWorker;
        if (worker != null) {
            worker.shutdown();
        }
    }

    @Override
    public void close() {
        shutdown();
    }

    private void enqueueEmbeddingIfNeeded(@NonNull MemoryFact committed) {
        AsyncEmbeddingWorker worker = this.embeddingWorker;
        EmbeddingPort port = this.embeddingPort;
        if (worker == null || port == null || !port.isConfigured()) {
            return;
        }
        int dims = port.dimensions();
        if (dims <= 0) {
            if (committed.embeddingCopy() == null
                    || !Objects.equals(committed.embeddingModelId(), port.activeModelId())) {
                worker.enqueueFact(committed);
            }
            return;
        }
        if (!committed.matchesEmbeddingSpace(port.activeModelId(), dims)) {
            worker.enqueueFact(committed);
        }
    }

    @NonNull
    private MemoryQuery enrichQueryWithLiveEmbedding(@NonNull MemoryQuery query) {
        if (!query.allowLiveEmbedding()) {
            return query;
        }
        EmbeddingPort port = this.embeddingPort;
        if (port == null || !port.isConfigured()) {
            return query;
        }
        if (query.queryEmbeddingCopy() != null) {
            return query;
        }
        if (query.queryText().isBlank()) {
            return query;
        }
        long timeoutMs = query.liveEmbeddingTimeoutMs() != null
                ? query.liveEmbeddingTimeoutMs()
                : QUERY_EMBED_TIMEOUT_MS;
        try {
            List<float[]> vectors = port.embedBatch(List.of(query.queryText()))
                    .get(timeoutMs, TimeUnit.MILLISECONDS);
            if (vectors != null && !vectors.isEmpty()) {
                float[] qVec = vectors.get(0);
                int expectedDims = port.dimensions();
                if (qVec != null && qVec.length > 0 && (expectedDims <= 0 || qVec.length == expectedDims)) {
                    return query.withQueryEmbedding(qVec, port.activeModelId());
                }
            }
        } catch (Exception ex) {
            logger.w(TAG, "Live query embedding skipped (fallback to lexical+graph): " + ex.getMessage());
        }
        return query;
    }
}
