package com.yovo.biz_agent.internal.kernel.memory;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.kernel.security.SecretRedactor;
import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.MemoryStore;
import com.yovo.biz_agent.model.memory.BiTemporalSpan;
import com.yovo.biz_agent.model.memory.FactLifecycleState;
import com.yovo.biz_agent.model.memory.KnowledgeRelation;
import com.yovo.biz_agent.model.memory.MemoryFact;
import com.yovo.biz_agent.model.memory.MemoryStatus;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 双时态事实冲突消解与生命周期状态机引擎（Zep / Graphiti + Mem0 融合）：
 * <ul>
 *   <li>{@code CANDIDATE -> REJECTED}：写入前强制经 {@link SecretRedactor} 脱敏，拦截隐私凭证、黑名单与极低置信度噪音；</li>
 *   <li>{@code CANDIDATE -> MERGED_INTO_EXISTING}：同 {@code (scope, subject, predicate)} 值等价时合并强化证据次数与置信度；</li>
 *   <li>{@code CANDIDATE -> ACTIVE} + 旧事实 {@code ACTIVE -> SUPERSEDED}：同槽位值矛盾时非破坏性失效旧事实并保留历史区间；</li>
 *   <li>{@code ACTIVE -> EXPIRED / ACTIVE -> FORGOTTEN}：支持 TTL 归档、重新唤醒与按主题级联遗忘。</li>
 * </ul>
 */
public final class BiTemporalConflictResolver {

    public static final double DEFAULT_MIN_CONFIDENCE = 0.35;
    private static final double MAX_REINFORCED_CONFIDENCE = 0.99;

    private static final Pattern SENSITIVE_SECRET_PATTERN = Pattern.compile(
            "(?i)(密码\\s*[:：是=]?\\s*\\S+|password\\s*[:=is]+\\s*\\S+|passcode\\s*[:=is]+\\s*\\S+|"
                    + "验证码\\s*[:：是=]?\\s*\\d{4,8}|verification\\s+code\\s*[:=is]+\\s*\\d{4,8}|"
                    + "银行卡号?\\s*[:：是=]?\\s*\\d{12,19}|身份证号?\\s*[:：是=]?\\s*\\d{15,18}[0-9Xx]?|"
                    + "\\bcvv\\s*[:=is]*\\s*\\d{3,4}\\b|\\bpin\\s*(?:code)?\\s*[:=is]+\\s*\\d{4,8}\\b|"
                    + "-----BEGIN\\s+(?:RSA\\s+|EC\\s+)?PRIVATE\\s+KEY-----)");

    private static final Set<String> FORBIDDEN_PREDICATES = Set.of(
            "password", "passcode", "pin", "api_key", "apikey", "secret", "secret_key",
            "access_token", "refresh_token", "private_key", "credit_card", "cvv",
            "bank_card", "id_card", "verification_code", "otp");

    private static final Set<String> NOISE_TOKENS = Set.of(
            "ok", "okay", "yes", "no", "hi", "hello", "hey", "thanks", "thx", "lol", "hmm",
            "嗯", "哦", "好", "好的", "行", "哈哈", "谢谢", "收到", "明白", "知道了", "你好");

    public enum ResolutionOutcome {
        ACTIVATED,
        MERGED_INTO_EXISTING,
        SUPERSEDED_EXISTING,
        REJECTED
    }

    public record ResolutionResult(
            @NonNull ResolutionOutcome outcome,
            @Nullable MemoryFact committedFact,
            @NonNull List<String> supersededFactIds,
            @NonNull String reason) {

        public ResolutionResult {
            Objects.requireNonNull(outcome, "outcome");
            supersededFactIds = List.copyOf(Objects.requireNonNull(supersededFactIds, "supersededFactIds"));
            Objects.requireNonNull(reason, "reason");
        }

        public boolean isCommitted() {
            return outcome != ResolutionOutcome.REJECTED && committedFact != null;
        }
    }

    public record ForgetReport(
            int forgottenFactCount,
            int removedRelationCount,
            @NonNull List<String> forgottenFactIds) {

        public ForgetReport {
            forgottenFactIds = List.copyOf(Objects.requireNonNull(forgottenFactIds, "forgottenFactIds"));
        }
    }

    private final MemoryStore store;
    private final AgentClock clock;
    private final double minConfidence;

    public BiTemporalConflictResolver(@NonNull MemoryStore store, @NonNull AgentClock clock) {
        this(store, clock, DEFAULT_MIN_CONFIDENCE);
    }

    public BiTemporalConflictResolver(
            @NonNull MemoryStore store,
            @NonNull AgentClock clock,
            double minConfidence) {
        this.store = Objects.requireNonNull(store, "store");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.minConfidence = Math.max(0.0, Math.min(1.0, minConfidence));
    }

    /**
     * 执行完整双时态写入治理管线：脱敏 -> 准入校验 -> 等价合并强化 / 冲突非破坏性失效 -> 持久化与图谱同步。
     */
    @NonNull
    public synchronized ResolutionResult resolveAndCommit(@NonNull MemoryFact candidate) {
        Objects.requireNonNull(candidate, "candidate");
        long now = clock.nowMs();

        if (candidate.confidence() < minConfidence) {
            return new ResolutionResult(
                    ResolutionOutcome.REJECTED,
                    null,
                    List.of(),
                    "confidence_below_threshold:" + candidate.confidence());
        }

        String rawContent = candidate.content().trim();
        String rawTitle = candidate.title().trim();
        String rawSubject = candidate.subject().trim();
        String rawPredicate = candidate.predicate().trim();
        String rawObject = candidate.objectValue().trim();

        if (isSensitiveBlacklist(rawTitle, rawContent, rawPredicate, rawObject)) {
            return new ResolutionResult(
                    ResolutionOutcome.REJECTED,
                    null,
                    List.of(),
                    "privacy_secret_blacklist");
        }

        String safeTitle = SecretRedactor.redact(rawTitle);
        String safeContent = SecretRedactor.redact(rawContent);
        String safeSubject = SecretRedactor.redact(rawSubject);
        String safePredicate = SecretRedactor.redact(rawPredicate);
        String safeObject = SecretRedactor.redact(rawObject);

        if (isOnlyRedactedOrNoise(safeContent, safeObject)) {
            return new ResolutionResult(
                    ResolutionOutcome.REJECTED,
                    null,
                    List.of(),
                    "low_signal_or_redacted_only");
        }

        long validFrom = candidate.temporal().validFromMs() > 0L
                ? candidate.temporal().validFromMs()
                : (candidate.createdAtMs() > 0L ? candidate.createdAtMs() : now);
        long recordedAt = candidate.temporal().recordedAtMs() > 0L
                ? candidate.temporal().recordedAtMs()
                : now;
        BiTemporalSpan activeSpan = BiTemporalSpan.activeFrom(validFrom, recordedAt);

        MemoryFact sanitized = new MemoryFact(
                candidate.id(),
                candidate.scope(),
                candidate.category(),
                safeTitle.isBlank() ? truncateTitle(safeContent) : safeTitle,
                safeContent,
                candidate.tags(),
                candidate.links(),
                candidate.confidence(),
                candidate.importance(),
                candidate.accessCount(),
                candidate.lastAccessedAtMs() > 0L ? candidate.lastAccessedAtMs() : now,
                candidate.sourceEpisodeId(),
                null,
                candidate.embeddingCopy(),
                MemoryStatus.ACTIVE,
                candidate.createdAtMs() > 0L ? candidate.createdAtMs() : now,
                now,
                safeSubject,
                safePredicate,
                safeObject,
                candidate.evidenceCount(),
                activeSpan,
                FactLifecycleState.ACTIVE,
                candidate.embeddingModelId(),
                candidate.embeddingDimensions(),
                candidate.sourceEpisodeIds());

        List<MemoryFact> activeInScope = store.listActiveFacts(sanitized.scope());

        if (sanitized.hasTriple()) {
            return resolveByTripleSlot(sanitized, activeInScope, now);
        }
        return resolveWithoutTriple(sanitized, activeInScope, now);
    }

    /** 显式将活跃事实标记为过期归档（{@code ACTIVE -> EXPIRED}）。 */
    @Nullable
    public synchronized MemoryFact expireFact(@NonNull String factId) {
        MemoryFact existing = store.loadFact(factId);
        if (existing == null || existing.lifecycleState() != FactLifecycleState.ACTIVE) {
            return null;
        }
        long now = clock.nowMs();
        MemoryFact expired = existing.withLifecycle(
                FactLifecycleState.EXPIRED,
                existing.temporal().expire(now),
                now);
        store.upsertFact(expired);
        return expired;
    }

    /** 将已过期的事实重新唤醒为活跃状态（{@code EXPIRED -> ACTIVE}）。 */
    @Nullable
    public synchronized MemoryFact reactivateFact(@NonNull String factId) {
        MemoryFact existing = store.loadFact(factId);
        if (existing == null || existing.lifecycleState() != FactLifecycleState.EXPIRED) {
            return null;
        }
        long now = clock.nowMs();
        MemoryFact active = existing.withLifecycle(
                FactLifecycleState.ACTIVE,
                existing.temporal().reactivate(),
                now);
        store.upsertFact(active);
        return active;
    }

    /** 显式单条遗忘（{@code ACTIVE / SUPERSEDED / EXPIRED -> FORGOTTEN} 并彻底从存储与索引摘除）。 */
    public synchronized boolean forgetFact(@NonNull String factId) {
        MemoryFact existing = store.loadFact(factId);
        if (existing == null) {
            return false;
        }
        store.deleteFact(factId);
        return true;
    }

    /**
     * Right-to-be-Forgotten 按主题/实体级联遗忘：
     * 覆盖当前活跃事实、已被替代的历史事实、过期事实以及关联知识图谱边，彻底从存储与检索索引摘除。
     */
    @NonNull
    public synchronized ForgetReport forgetByTopic(@NonNull String topic) {
        String normalizedTopic = normalizeValue(topic);
        if (normalizedTopic.isEmpty()) {
            return new ForgetReport(0, 0, List.of());
        }
        List<MemoryFact> allFacts = store instanceof BiTemporalFactStore biStore
                ? biStore.listAllFacts(null)
                : store.listActiveFacts(null);
        List<String> forgottenIds = new ArrayList<>();
        for (MemoryFact fact : allFacts) {
            if (matchesTopic(fact, normalizedTopic)) {
                store.deleteFact(fact.id());
                forgottenIds.add(fact.id());
            }
        }
        int removedRelations = 0;
        if (store instanceof BiTemporalFactStore biStore) {
            removedRelations = biStore.removeRelationsMatching(normalizedTopic);
        }
        return new ForgetReport(forgottenIds.size(), removedRelations, forgottenIds);
    }

    @NonNull
    private ResolutionResult resolveByTripleSlot(
            @NonNull MemoryFact incoming,
            @NonNull List<MemoryFact> activeInScope,
            long now) {
        String incomingSubj = normalizeSlot(incoming.subject());
        String incomingPred = normalizeSlot(incoming.predicate());
        String incomingObj = normalizeValue(incoming.objectValue());

        List<MemoryFact> sameSlot = new ArrayList<>();
        for (MemoryFact existing : activeInScope) {
            if (!existing.hasTriple() || existing.id().equals(incoming.id())) {
                continue;
            }
            if (normalizeSlot(existing.subject()).equals(incomingSubj)
                    && normalizeSlot(existing.predicate()).equals(incomingPred)) {
                sameSlot.add(existing);
            }
        }

        // 1. 检查是否存在同槽位值等价事实 -> 合并强化（MERGED_INTO_EXISTING）
        for (MemoryFact existing : sameSlot) {
            if (isEquivalentValue(existing.objectValue(), incomingObj, existing.content(), incoming.content())) {
                MemoryFact reinforced = reinforceExisting(existing, incoming, now);
                store.upsertFact(reinforced);
                syncRelationIfTriple(reinforced, now);
                return new ResolutionResult(
                        ResolutionOutcome.MERGED_INTO_EXISTING,
                        reinforced,
                        List.of(),
                        "equivalent_slot_reinforced");
            }
        }

        // 2. 同槽位值矛盾 -> 非破坏性失效旧事实（ACTIVE -> SUPERSEDED），写入新活跃事实
        if (!sameSlot.isEmpty()) {
            List<String> supersededIds = new ArrayList<>();
            long validFromBoundary = incoming.temporal().validFromMs();
            for (MemoryFact priorFact : sameSlot) {
                MemoryFact superseded = priorFact.withSuperseded(incoming.id(), validFromBoundary, now);
                store.upsertFact(superseded);
                if (priorFact.hasTriple() && !priorFact.objectValue().isBlank()) {
                    store.invalidateRelation(
                            priorFact.subject(),
                            priorFact.predicate().toUpperCase(Locale.ROOT),
                            priorFact.objectValue(),
                            now);
                }
                supersededIds.add(priorFact.id());
            }
            store.upsertFact(incoming);
            syncRelationIfTriple(incoming, now);
            return new ResolutionResult(
                    ResolutionOutcome.SUPERSEDED_EXISTING,
                    incoming,
                    supersededIds,
                    "slot_value_conflict_superseded");
        }

        // 3. 全新槽位 -> 直接激活（CANDIDATE -> ACTIVE）
        store.upsertFact(incoming);
        syncRelationIfTriple(incoming, now);
        return new ResolutionResult(
                ResolutionOutcome.ACTIVATED,
                incoming,
                List.of(),
                "new_triple_activated");
    }

    @NonNull
    private ResolutionResult resolveWithoutTriple(
            @NonNull MemoryFact incoming,
            @NonNull List<MemoryFact> activeInScope,
            long now) {
        String incomingNormContent = normalizeValue(incoming.content());
        for (MemoryFact existing : activeInScope) {
            if (existing.id().equals(incoming.id())) {
                continue;
            }
            if (existing.category() == incoming.category()
                    && normalizeValue(existing.content()).equals(incomingNormContent)) {
                MemoryFact reinforced = reinforceExisting(existing, incoming, now);
                store.upsertFact(reinforced);
                return new ResolutionResult(
                        ResolutionOutcome.MERGED_INTO_EXISTING,
                        reinforced,
                        List.of(),
                        "equivalent_content_reinforced");
            }
        }
        store.upsertFact(incoming);
        return new ResolutionResult(
                ResolutionOutcome.ACTIVATED,
                incoming,
                List.of(),
                "new_fact_activated");
    }

    @NonNull
    private MemoryFact reinforceExisting(
            @NonNull MemoryFact existing,
            @NonNull MemoryFact incoming,
            long now) {
        // 3. 等价强化：若 incoming 来源情景已被记录（例如让路/重试重复提交），保持幂等不重复累加证据与置信度
        boolean alreadySeenEpisode = isDuplicateEpisodeReinforcement(existing, incoming);
        int nextEvidence = alreadySeenEpisode
                ? existing.evidenceCount()
                : existing.evidenceCount() + incoming.evidenceCount();
        double boostedConfidence = alreadySeenEpisode
                ? existing.confidence()
                : Math.min(
                MAX_REINFORCED_CONFIDENCE,
                Math.max(
                        Math.max(existing.confidence(), incoming.confidence()),
                        1.0 - (1.0 - existing.confidence()) * (1.0 - 0.5 * incoming.confidence())));
        double nextImportance = Math.max(existing.importance(), incoming.importance());
        List<String> mergedTags = mergeUnique(existing.tags(), incoming.tags());
        List<String> mergedLinks = mergeUnique(existing.links(), incoming.links());
        List<String> mergedEpisodes = mergeUnique(existing.sourceEpisodeIds(), incoming.sourceEpisodeIds());
        String primaryEp = existing.sourceEpisodeId() != null
                ? existing.sourceEpisodeId()
                : (mergedEpisodes.isEmpty() ? null : mergedEpisodes.get(0));
        float[] vec = existing.embeddingCopy() != null ? existing.embeddingCopy() : incoming.embeddingCopy();
        String modelId = existing.embeddingCopy() != null
                ? existing.embeddingModelId()
                : incoming.embeddingModelId();
        int dims = vec != null ? vec.length : Math.max(existing.embeddingDimensions(), incoming.embeddingDimensions());

        return new MemoryFact(
                existing.id(),
                existing.scope(),
                existing.category(),
                existing.title(),
                existing.content(),
                mergedTags,
                mergedLinks,
                boostedConfidence,
                nextImportance,
                existing.accessCount(),
                now,
                primaryEp,
                existing.supersededById(),
                vec,
                MemoryStatus.ACTIVE,
                existing.createdAtMs(),
                now,
                existing.subject(),
                existing.predicate(),
                existing.objectValue(),
                nextEvidence,
                existing.temporal(),
                FactLifecycleState.ACTIVE,
                modelId,
                dims,
                mergedEpisodes);
    }

    private void syncRelationIfTriple(@NonNull MemoryFact fact, long now) {
        if (fact.hasTriple() && !fact.objectValue().isBlank()) {
            store.upsertRelation(new KnowledgeRelation(
                    fact.subject(),
                    fact.predicate().toUpperCase(Locale.ROOT),
                    fact.objectValue(),
                    fact.confidence(),
                    now));
        }
    }

    /**
     * 校验并脱敏候选知识图谱关系边：拦截隐私凭证、黑名单谓词与纯噪音边，防止被拒事实的敏感内容通过 KG 通道泄漏。
     */
    @Nullable
    public static KnowledgeRelation sanitizeRelation(@NonNull KnowledgeRelation relation) {
        Objects.requireNonNull(relation, "relation");
        String rawSrc = relation.sourceEntity().trim();
        String rawRel = relation.relationType().trim();
        String rawDst = relation.targetEntity().trim();
        if (rawSrc.isEmpty() || rawRel.isEmpty() || rawDst.isEmpty()) {
            return null;
        }
        if (isSensitiveBlacklist(rawSrc, rawSrc + " " + rawRel + " " + rawDst, rawRel, rawDst)) {
            return null;
        }
        String safeSrc = SecretRedactor.redact(rawSrc);
        String safeRel = SecretRedactor.redact(rawRel);
        String safeDst = SecretRedactor.redact(rawDst);
        if (isOnlyRedactedOrNoise(safeSrc, "")
                || isOnlyRedactedOrNoise(safeDst, safeDst)
                || safeRel.contains("***REDACTED***")) {
            return null;
        }
        return new KnowledgeRelation(
                safeSrc,
                safeRel,
                safeDst,
                relation.confidence(),
                relation.updatedAtMs());
    }

    private static boolean isDuplicateEpisodeReinforcement(
            @NonNull MemoryFact existing,
            @NonNull MemoryFact incoming) {
        List<String> incomingEpisodes = incoming.sourceEpisodeIds();
        if (incomingEpisodes.isEmpty() || existing.sourceEpisodeIds().isEmpty()) {
            return false;
        }
        return existing.sourceEpisodeIds().containsAll(incomingEpisodes);
    }

    private static boolean isSensitiveBlacklist(
            @NonNull String title,
            @NonNull String content,
            @NonNull String predicate,
            @NonNull String objectValue) {
        if (!predicate.isBlank() && FORBIDDEN_PREDICATES.contains(normalizeSlot(predicate))) {
            return true;
        }
        String combined = title + " " + content + " " + objectValue;
        return SENSITIVE_SECRET_PATTERN.matcher(combined).find();
    }

    private static boolean isOnlyRedactedOrNoise(@NonNull String content, @NonNull String objectValue) {
        String clean = content.replace("sk-***REDACTED***", "")
                .replace("Bearer ***REDACTED***", "")
                .replace("***REDACTED***", "")
                .trim();
        String norm = normalizeValue(clean);
        if (norm.length() < 2) {
            return true;
        }
        if (NOISE_TOKENS.contains(norm)) {
            return true;
        }
        if (!objectValue.isBlank()) {
            String strippedObj = objectValue.replace("sk-***REDACTED***", "")
                    .replace("Bearer ***REDACTED***", "")
                    .replace("***REDACTED***", "")
                    .trim();
            if (strippedObj.isEmpty()) {
                return true;
            }
        }
        return false;
    }

    private static boolean isEquivalentValue(
            @NonNull String existingObject,
            @NonNull String incomingNormObject,
            @NonNull String existingContent,
            @NonNull String incomingContent) {
        String existingNormObj = normalizeValue(existingObject);
        if (!existingNormObj.isEmpty() && !incomingNormObject.isEmpty()) {
            return existingNormObj.equals(incomingNormObject);
        }
        return normalizeValue(existingContent).equals(normalizeValue(incomingContent));
    }

    private static boolean matchesTopic(@NonNull MemoryFact fact, @NonNull String normalizedTopic) {
        if (normalizeValue(fact.title()).contains(normalizedTopic)
                || normalizeValue(fact.content()).contains(normalizedTopic)
                || normalizeValue(fact.subject()).contains(normalizedTopic)
                || normalizeValue(fact.predicate()).contains(normalizedTopic)
                || normalizeValue(fact.objectValue()).contains(normalizedTopic)) {
            return true;
        }
        for (String tag : fact.tags()) {
            if (normalizeValue(tag).contains(normalizedTopic)) {
                return true;
            }
        }
        for (String link : fact.links()) {
            if (normalizeValue(link).contains(normalizedTopic)) {
                return true;
            }
        }
        return false;
    }

    @NonNull
    private static List<String> mergeUnique(@NonNull List<String> a, @NonNull List<String> b) {
        Set<String> set = new LinkedHashSet<>(a);
        set.addAll(b);
        return List.copyOf(set);
    }

    @NonNull
    private static String normalizeSlot(@NonNull String raw) {
        return raw.trim().toLowerCase(Locale.ROOT).replaceAll("[\\s-]+", "_");
    }

    @NonNull
    private static String normalizeValue(@NonNull String raw) {
        String lower = raw.trim().toLowerCase(Locale.ROOT).replaceAll("\\s+", " ");
        return lower.replaceAll("[。.,!！?？;；]+$", "").trim();
    }

    @NonNull
    private static String truncateTitle(@NonNull String content) {
        String trimmed = content.trim();
        return trimmed.length() <= 36 ? trimmed : trimmed.substring(0, 36);
    }
}
