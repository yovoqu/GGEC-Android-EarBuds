package com.yovo.biz_agent.internal.kernel.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.model.model.ModelCandidate;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelDescriptor;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ModelRequirement;
import com.yovo.biz_agent.model.model.ModelResolution;
import com.yovo.biz_agent.model.model.ModelRole;
import com.yovo.biz_agent.model.model.ModelTier;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 四级优先级角色模型路由器（L1 显式覆写 -> L2 单 Agent 绑定 -> L3 全局/角色槽位默认 -> L4 能力契合度自动降级）：
 * <ul>
 *   <li>支持按 {@link ModelRole}（PRIMARY / REASONER / UTILITY_FAST / EXTRACTION / EMBEDDING / RERANK）感知选型；</li>
 *   <li>支持 {@link #resolveCandidates} 导出按健康度与优先级排序的候选端点列表，自动跳过 5xx 熔断与 429 冷却中端点，支撑首字前自动 Failover。</li>
 * </ul>
 */
public final class ModelRouter {

    private final ModelPoolPort pool;
    private final EndpointCircuitBreaker circuitBreaker;

    public ModelRouter(@NonNull ModelPoolPort pool, @NonNull EndpointCircuitBreaker circuitBreaker) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.circuitBreaker = Objects.requireNonNull(circuitBreaker, "circuitBreaker");
    }

    @NonNull
    public EndpointCircuitBreaker circuitBreaker() {
        return circuitBreaker;
    }

    @NonNull
    public ModelResolution resolve(
            @NonNull String agentId,
            @NonNull ModelRequirement requirement,
            @Nullable ModelRef invocationOverride) {
        return resolveInternal(agentId, null, requirement, invocationOverride);
    }

    /** 按模型角色（不限定 Agent 绑定）解析最匹配的健康模型端点。 */
    @NonNull
    public ModelResolution resolveForRole(
            @NonNull ModelRole role,
            @NonNull ModelRequirement requirement) {
        Objects.requireNonNull(role, "role");
        Objects.requireNonNull(requirement, "requirement");
        return resolveInternal(null, role, requirement, null);
    }

    /** 按 Agent + 模型角色 + 可选显式覆写解析最匹配的健康模型端点。 */
    @NonNull
    public ModelResolution resolveForRole(
            @NonNull String agentId,
            @NonNull ModelRole role,
            @NonNull ModelRequirement requirement,
            @Nullable ModelRef invocationOverride) {
        Objects.requireNonNull(agentId, "agentId");
        Objects.requireNonNull(role, "role");
        Objects.requireNonNull(requirement, "requirement");
        return resolveInternal(agentId, role, requirement, invocationOverride);
    }

    /**
     * 返回满足能力需求且当前健康（非 OPEN 熔断、非 429 冷却）的候选端点列表（按优先级与契合度降序），
     * 供推理循环在首字前失败时自动 Failover。
     */
    @NonNull
    public List<ResolvedModelEndpoint> resolveCandidates(@NonNull ModelRequirement requirement) {
        Objects.requireNonNull(requirement, "requirement");
        return resolveCandidates(null, null, requirement, null);
    }

    /**
     * 返回满足 Agent / 角色 / 能力需求且当前健康（自动跳过 OPEN 熔断与 429 冷却中端点）的有序候选端点列表。
     */
    @NonNull
    public List<ResolvedModelEndpoint> resolveCandidates(
            @Nullable String agentId,
            @Nullable ModelRole role,
            @NonNull ModelRequirement requirement,
            @Nullable ModelRef invocationOverride) {
        Objects.requireNonNull(requirement, "requirement");
        List<ModelDescriptor> allModels = pool.listModels();
        Map<String, ModelDescriptor> byKey = indexByKey(allModels);

        List<ResolvedModelEndpoint> ordered = new ArrayList<>();
        Set<String> seenKeys = new LinkedHashSet<>();

        // L1: 本次调用显式覆写（仅当健康时进入候选）
        if (invocationOverride != null) {
            appendHealthyCandidate(byKey.get(invocationOverride.key()), requirement, seenKeys, ordered);
        }

        // L2: 单 Agent 绑定（仅 PRIMARY 或未指定角色时优先采用单 Agent 绑定）
        if (agentId != null && (role == null || role == ModelRole.PRIMARY)) {
            ModelRef boundRef = pool.perAgentBindings().get(agentId);
            if (boundRef != null) {
                appendHealthyCandidate(byKey.get(boundRef.key()), requirement, seenKeys, ordered);
            }
        }

        // L3: 全局槽位默认（按 ModelRole 匹配优先槽位）
        ModelCapabilitySlot slot = resolveSlotForRole(role, requirement);
        ModelRef globalDefault = pool.globalDefaults().get(slot);
        if (globalDefault != null) {
            appendHealthyCandidate(byKey.get(globalDefault.key()), requirement, seenKeys, ordered);
        }
        if (slot != requirement.defaultSlot()) {
            ModelRef reqDefault = pool.globalDefaults().get(requirement.defaultSlot());
            if (reqDefault != null) {
                appendHealthyCandidate(byKey.get(reqDefault.key()), requirement, seenKeys, ordered);
            }
        }

        // L4: 所有满足必需能力且已配置的健康模型，按角色感知契合度降序排列
        List<ModelDescriptor> compatibleConfigured = new ArrayList<>();
        List<ModelDescriptor> compatibleHealthy = new ArrayList<>();
        for (ModelDescriptor d : allModels) {
            if (!d.configured() || !satisfiesRequired(d, requirement)) {
                continue;
            }
            compatibleConfigured.add(d);
            if (seenKeys.contains(d.ref().key())) {
                continue;
            }
            if (circuitBreaker.isUnavailable(d.ref())) {
                continue;
            }
            compatibleHealthy.add(d);
        }
        compatibleHealthy.sort(Comparator.comparingInt(
                (ModelDescriptor d) -> score(d, requirement, role)).reversed());

        for (ModelDescriptor d : compatibleHealthy) {
            appendHealthyCandidate(d, requirement, seenKeys, ordered);
        }

        // 若全部兼容端点均处于熔断/冷却期，镜像 resolve() 语义：返回剩余冷却最短的最佳单个兼容端点，
        // 避免单模型用户在 1 秒 429 冷却期间直接无候选死锁。
        if (ordered.isEmpty() && !compatibleConfigured.isEmpty()) {
            compatibleConfigured.sort(Comparator.comparingLong(
                    (ModelDescriptor d) -> circuitBreaker.remainingCooldownMs(d.ref()))
                    .thenComparing(Comparator.comparingInt(
                            (ModelDescriptor d) -> score(d, requirement, role)).reversed()));
            for (ModelDescriptor d : compatibleConfigured) {
                ResolvedModelEndpoint fallback = pool.resolveEndpoint(d.ref());
                if (fallback != null) {
                    ordered.add(fallback);
                    break;
                }
            }
        }
        return List.copyOf(ordered);
    }

    /** 列出所有满足某 Agent 必需能力的模型候选（供 UI 动态展示，不再硬编码枚举）。 */
    @NonNull
    public List<ModelCandidate> compatibleModelsFor(
            @NonNull String agentId,
            @NonNull ModelRequirement requirement) {
        ModelRef boundRef = pool.perAgentBindings().get(agentId);
        ModelRef activeRef = boundRef != null
                ? boundRef
                : pool.globalDefaults().get(requirement.defaultSlot());
        List<ModelCandidate> result = new ArrayList<>();
        for (ModelDescriptor d : pool.listModels()) {
            if (!satisfiesRequired(d, requirement)) {
                continue;
            }
            boolean isActive = activeRef != null && activeRef.equals(d.ref());
            result.add(new ModelCandidate(
                    d,
                    isActive,
                    circuitBreaker.isUnavailable(d.ref()),
                    score(d, requirement, null)));
        }
        result.sort(Comparator.comparingInt(ModelCandidate::compatibilityScore).reversed());
        return List.copyOf(result);
    }

    public void recordSuccess(@NonNull ModelRef ref) {
        circuitBreaker.recordSuccess(ref);
    }

    public void recordFailure(@NonNull ModelRef ref) {
        circuitBreaker.recordFailure(ref);
    }

    public void recordRateLimit(@NonNull ModelRef ref, long retryAfterMs) {
        circuitBreaker.recordRateLimit(ref, retryAfterMs);
    }

    public void recordRateLimit(@NonNull String endpointKey, long retryAfterMs) {
        circuitBreaker.recordRateLimit(endpointKey, retryAfterMs);
    }

    @NonNull
    private ModelResolution resolveInternal(
            @Nullable String agentId,
            @Nullable ModelRole role,
            @NonNull ModelRequirement requirement,
            @Nullable ModelRef invocationOverride) {
        List<ModelDescriptor> allModels = pool.listModels();
        Map<String, ModelDescriptor> byKey = indexByKey(allModels);

        // L1: 本次调用显式指定
        if (invocationOverride != null) {
            ModelResolution direct = tryCandidate(
                    byKey.get(invocationOverride.key()),
                    requirement,
                    ModelResolution.ResolutionSource.L1_INVOCATION_OVERRIDE,
                    false);
            if (direct != null) {
                return direct;
            }
        }

        // L2: 单 Agent 专属绑定（对 PRIMARY 或未指定角色生效）
        if (agentId != null && (role == null || role == ModelRole.PRIMARY)) {
            ModelRef boundRef = pool.perAgentBindings().get(agentId);
            if (boundRef != null) {
                ModelResolution bound = tryCandidate(
                        byKey.get(boundRef.key()),
                        requirement,
                        ModelResolution.ResolutionSource.L2_PER_AGENT_BINDING,
                        true);
                if (bound != null) {
                    return bound;
                }
            }
        }

        // L3: 全局/角色能力槽位默认
        ModelCapabilitySlot slot = resolveSlotForRole(role, requirement);
        ModelRef globalDefault = pool.globalDefaults().get(slot);
        if (globalDefault != null && (role == null || matchesRolePreference(byKey.get(globalDefault.key()), role))) {
            ModelResolution defRes = tryCandidate(
                    byKey.get(globalDefault.key()),
                    requirement,
                    ModelResolution.ResolutionSource.L3_GLOBAL_DEFAULT,
                    true);
            if (defRes != null) {
                return defRes;
            }
        }

        // L4: 能力匹配自动降级链（过滤所有满足必需能力 + 已配置 + 健康模型并按契合度降序）
        List<ModelDescriptor> compatibleConfigured = new ArrayList<>();
        ModelRef unconfiguredSuggestion = null;
        for (ModelDescriptor d : allModels) {
            if (!satisfiesRequired(d, requirement)) {
                continue;
            }
            if (!d.configured()) {
                if (unconfiguredSuggestion == null) {
                    unconfiguredSuggestion = d.ref();
                }
                continue;
            }
            compatibleConfigured.add(d);
        }
        compatibleConfigured.sort(Comparator.comparingInt(
                (ModelDescriptor d) -> score(d, requirement, role)).reversed());

        // 优先挑选未熔断且未处于 429 冷却的健康模型
        for (ModelDescriptor d : compatibleConfigured) {
            if (!circuitBreaker.isUnavailable(d.ref())) {
                ResolvedModelEndpoint endpoint = pool.resolveEndpoint(d.ref());
                if (endpoint != null) {
                    return new ModelResolution.Resolved(
                            endpoint, ModelResolution.ResolutionSource.L4_AUTO_CAPABILITY_FALLBACK);
                }
            }
        }
        // 若全部兼容模型均处于熔断/冷却态，优先选择剩余冷却最短的最佳兼容模型作为最后兜底
        compatibleConfigured.sort(Comparator.comparingLong(
                (ModelDescriptor d) -> circuitBreaker.remainingCooldownMs(d.ref()))
                .thenComparing(Comparator.comparingInt(
                        (ModelDescriptor d) -> score(d, requirement, role)).reversed()));
        for (ModelDescriptor d : compatibleConfigured) {
            ResolvedModelEndpoint endpoint = pool.resolveEndpoint(d.ref());
            if (endpoint != null) {
                return new ModelResolution.Resolved(
                        endpoint, ModelResolution.ResolutionSource.L4_AUTO_CAPABILITY_FALLBACK);
            }
        }

        if (unconfiguredSuggestion != null) {
            return new ModelResolution.NotConfigured(
                    unconfiguredSuggestion,
                    "Compatible model is not configured with credentials: " + unconfiguredSuggestion.key());
        }
        if (globalDefault != null && byKey.containsKey(globalDefault.key())) {
            ModelDescriptor defDesc = byKey.get(globalDefault.key());
            if (defDesc != null && !defDesc.configured() && satisfiesRequired(defDesc, requirement)) {
                return new ModelResolution.NotConfigured(globalDefault, "Default model credentials missing");
            }
        }
        Set<ModelCapability> missing = new LinkedHashSet<>(requirement.requiredCapabilities());
        return new ModelResolution.MissingCapability(
                missing, "No model satisfies required capabilities: " + missing);
    }

    private void appendHealthyCandidate(
            @Nullable ModelDescriptor descriptor,
            @NonNull ModelRequirement requirement,
            @NonNull Set<String> seenKeys,
            @NonNull List<ResolvedModelEndpoint> out) {
        if (descriptor == null || !descriptor.configured() || !satisfiesRequired(descriptor, requirement)) {
            return;
        }
        String key = descriptor.ref().key();
        if (seenKeys.contains(key)) {
            return;
        }
        if (circuitBreaker.isUnavailable(key)) {
            return;
        }
        ResolvedModelEndpoint endpoint = pool.resolveEndpoint(descriptor.ref());
        if (endpoint != null) {
            seenKeys.add(key);
            out.add(endpoint);
        }
    }

    @Nullable
    private ModelResolution tryCandidate(
            @Nullable ModelDescriptor descriptor,
            @NonNull ModelRequirement requirement,
            @NonNull ModelResolution.ResolutionSource source,
            boolean respectCircuitBreaker) {
        if (descriptor == null || !satisfiesRequired(descriptor, requirement)) {
            return null;
        }
        if (!descriptor.configured()) {
            return null;
        }
        if (respectCircuitBreaker && circuitBreaker.isUnavailable(descriptor.ref())) {
            return null;
        }
        ResolvedModelEndpoint endpoint = pool.resolveEndpoint(descriptor.ref());
        if (endpoint == null) {
            return null;
        }
        return new ModelResolution.Resolved(endpoint, source);
    }

    @NonNull
    private static Map<String, ModelDescriptor> indexByKey(@NonNull List<ModelDescriptor> models) {
        Map<String, ModelDescriptor> byKey = new HashMap<>(models.size() * 2 + 1);
        for (ModelDescriptor d : models) {
            byKey.put(d.ref().key(), d);
        }
        return byKey;
    }

    @NonNull
    private static ModelCapabilitySlot resolveSlotForRole(
            @Nullable ModelRole role,
            @NonNull ModelRequirement requirement) {
        if (role == null) {
            return requirement.defaultSlot();
        }
        return switch (role) {
            case UTILITY_FAST -> ModelCapabilitySlot.DEFAULT_FAST_UTILITY;
            case EMBEDDING -> ModelCapabilitySlot.DEFAULT_EMBEDDING;
            case PRIMARY, REASONER, EXTRACTION, RERANK -> requirement.defaultSlot();
        };
    }

    private static boolean matchesRolePreference(
            @Nullable ModelDescriptor descriptor,
            @NonNull ModelRole role) {
        if (descriptor == null) {
            return false;
        }
        return switch (role) {
            case REASONER -> descriptor.tier() == ModelTier.REASONING
                    || descriptor.supports(ModelCapability.REASONING);
            case UTILITY_FAST -> descriptor.tier() == ModelTier.ULTRA_FAST
                    || descriptor.tier() == ModelTier.FAST;
            case EMBEDDING -> descriptor.supports(ModelCapability.EMBEDDING);
            case RERANK -> descriptor.supports(ModelCapability.RERANK);
            case EXTRACTION -> descriptor.supports(ModelCapability.JSON_SCHEMA);
            case PRIMARY -> true;
        };
    }

    private static boolean satisfiesRequired(
            @NonNull ModelDescriptor descriptor,
            @NonNull ModelRequirement requirement) {
        if (!descriptor.supportsAll(requirement.requiredCapabilities())) {
            return false;
        }
        if (requirement.minContextWindow() > 0 && descriptor.contextWindow() != null) {
            return descriptor.contextWindow() >= requirement.minContextWindow();
        }
        return true;
    }

    private static int score(
            @NonNull ModelDescriptor descriptor,
            @NonNull ModelRequirement requirement,
            @Nullable ModelRole role) {
        int pts = 0;
        if (descriptor.configured()) {
            pts += 100;
        }
        if (descriptor.tier() == requirement.preferredTier()) {
            pts += 30;
        }
        for (ModelCapability pref : requirement.preferredCapabilities()) {
            if (descriptor.supports(pref)) {
                pts += 15;
            }
        }
        if (role != null) {
            pts += roleBonus(descriptor, role);
        }
        return pts;
    }

    private static int roleBonus(@NonNull ModelDescriptor descriptor, @NonNull ModelRole role) {
        return switch (role) {
            case REASONER -> (descriptor.tier() == ModelTier.REASONING ? 45 : 0)
                    + (descriptor.supports(ModelCapability.REASONING) ? 35 : 0);
            case UTILITY_FAST -> (descriptor.tier() == ModelTier.ULTRA_FAST ? 45
                    : (descriptor.tier() == ModelTier.FAST ? 30 : 0));
            case EXTRACTION -> (descriptor.supports(ModelCapability.JSON_SCHEMA) ? 40 : 0)
                    + (descriptor.tier() == ModelTier.FAST || descriptor.tier() == ModelTier.BALANCED ? 15 : 0);
            case EMBEDDING -> descriptor.supports(ModelCapability.EMBEDDING) ? 50 : 0;
            case RERANK -> descriptor.supports(ModelCapability.RERANK) ? 50 : 0;
            case PRIMARY -> 0;
        };
    }
}
