package com.yovo.biz_agent.internal.kernel.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.model.model.ModelCandidate;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelDescriptor;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ModelRequirement;
import com.yovo.biz_agent.model.model.ModelResolution;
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
 * 四级优先级模型路由器（L1 显式覆写 -> L2 单 Agent 绑定 -> L3 全局槽位默认 -> L4 能力自动匹配 + 熔断降级）。
 */
public final class ModelRouter {

    private final ModelPoolPort pool;
    private final EndpointCircuitBreaker circuitBreaker;

    public ModelRouter(@NonNull ModelPoolPort pool, @NonNull EndpointCircuitBreaker circuitBreaker) {
        this.pool = Objects.requireNonNull(pool, "pool");
        this.circuitBreaker = Objects.requireNonNull(circuitBreaker, "circuitBreaker");
    }

    @NonNull
    public ModelResolution resolve(
            @NonNull String agentId,
            @NonNull ModelRequirement requirement,
            @Nullable ModelRef invocationOverride) {
        List<ModelDescriptor> allModels = pool.listModels();
        Map<String, ModelDescriptor> byKey = new HashMap<>(allModels.size() * 2);
        for (ModelDescriptor d : allModels) {
            byKey.put(d.ref().key(), d);
        }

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

        // L2: 单 Agent 专属绑定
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

        // L3: 全局能力槽位默认
        ModelRef globalDefault = pool.globalDefaults().get(requirement.defaultSlot());
        if (globalDefault != null) {
            ModelResolution defRes = tryCandidate(
                    byKey.get(globalDefault.key()),
                    requirement,
                    ModelResolution.ResolutionSource.L3_GLOBAL_DEFAULT,
                    true);
            if (defRes != null) {
                return defRes;
            }
        }

        // L4: 能力匹配自动降级链（过滤所有满足必需能力 + 已配置 + 未熔断的模型并按契合度降序）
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
                (ModelDescriptor d) -> score(d, requirement)).reversed());

        // 优先挑选未熔断的健康模型
        for (ModelDescriptor d : compatibleConfigured) {
            if (!circuitBreaker.isOpen(d.ref())) {
                ResolvedModelEndpoint endpoint = pool.resolveEndpoint(d.ref());
                if (endpoint != null) {
                    return new ModelResolution.Resolved(
                            endpoint, ModelResolution.ResolutionSource.L4_AUTO_CAPABILITY_FALLBACK);
                }
            }
        }
        // 若全部兼容模型均处于熔断态，尝试最佳兼容模型作为最后兜底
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
                    circuitBreaker.isOpen(d.ref()),
                    score(d, requirement)));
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
        if (respectCircuitBreaker && circuitBreaker.isOpen(descriptor.ref())) {
            return null;
        }
        ResolvedModelEndpoint endpoint = pool.resolveEndpoint(descriptor.ref());
        if (endpoint == null) {
            return null;
        }
        return new ModelResolution.Resolved(endpoint, source);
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
            @NonNull ModelRequirement requirement) {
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
        return pts;
    }
}
