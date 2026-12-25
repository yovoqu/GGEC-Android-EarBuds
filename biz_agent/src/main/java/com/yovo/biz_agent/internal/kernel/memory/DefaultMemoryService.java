package com.yovo.biz_agent.internal.kernel.memory;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.MemoryService;
import com.yovo.biz_agent.internal.port.MemoryStore;
import com.yovo.biz_agent.internal.kernel.security.SecretRedactor;
import com.yovo.biz_agent.model.memory.CoreMemoryBlock;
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

/**
 * 统一记忆门面：包装任意 MemoryStore（DOCUMENT_VAULT / SQLITE_HYBRID / DISABLED），
 * 强制凭据脱敏、作用域隔离与无痕模式开关。
 */
public final class DefaultMemoryService implements MemoryService {

    private final MemoryStore store;
    private final HybridMemoryRetriever retriever;
    private final AgentClock clock;
    private volatile boolean enabled;

    public DefaultMemoryService(
            @NonNull MemoryStore store,
            @NonNull AgentClock clock,
            boolean initialEnabled) {
        this.store = Objects.requireNonNull(store, "store");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.retriever = new HybridMemoryRetriever(clock);
        this.enabled = initialEnabled && store.backendMode() != MemoryBackendMode.DISABLED;
    }

    @NonNull
    public MemoryStore underlyingStore() {
        return store;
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
    public void setEnabled(boolean enabled) {
        this.enabled = enabled && store.backendMode() != MemoryBackendMode.DISABLED;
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
        String merged = base.isEmpty() ? safeAdd : (base + "\n- " + safeAdd);
        int limit = maxChars > 0 ? maxChars : (existing != null ? existing.maxChars() : 1_600);
        if (merged.length() > limit) {
            merged = merged.substring(merged.length() - limit);
        }
        store.saveCoreBlock(new CoreMemoryBlock(key, merged, limit, clock.nowMs()));
    }

    public void bootstrapCoreDefaults(@NonNull String defaultSoulContent) {
        if (!isEnabled() || defaultSoulContent.isBlank()) {
            return;
        }
        if (store.loadCoreBlock(CORE_KEY_SOUL) == null) {
            store.saveCoreBlock(new CoreMemoryBlock(
                    CORE_KEY_SOUL, SecretRedactor.redact(defaultSoulContent.trim()), 1_600, clock.nowMs()));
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
        MemoryFact fact = new MemoryFact(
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
                now);
        if (isEnabled()) {
            store.upsertFact(fact);
        }
        return fact;
    }

    @NonNull
    @Override
    public List<MemoryHit> retrieve(@NonNull MemoryQuery query) {
        if (!isEnabled()) {
            return List.of();
        }
        return retriever.search(store, query);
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
        MemoryFact safe = new MemoryFact(
                fact.id(), fact.scope(), fact.category(),
                SecretRedactor.redact(fact.title()),
                SecretRedactor.redact(fact.content()),
                fact.tags(), fact.links(),
                fact.confidence(), fact.importance(),
                fact.accessCount(), fact.lastAccessedAtMs(),
                fact.sourceEpisodeId(), fact.supersededById(),
                fact.embeddingCopy(), fact.status(),
                fact.createdAtMs(), fact.updatedAtMs());
        store.upsertFact(safe);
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
                    .append("]: ").append(f.content()).append('\n');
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
        if (!isEnabled()) {
            return;
        }
        store.deleteFact(factId);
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
    }
}
