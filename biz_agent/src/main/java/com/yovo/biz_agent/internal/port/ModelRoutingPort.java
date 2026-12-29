package com.yovo.biz_agent.internal.port;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.model.ModelCandidate;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ModelRequirement;
import com.yovo.biz_agent.model.model.ModelResolution;
import com.yovo.biz_agent.model.model.ModelRole;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;

import java.util.List;

/**
 * 纯 Java 21 角色感知模型路由与端点健康反馈端口（隔离具体路由实现，便于确定性单测与多脑解耦）。
 */
public interface ModelRoutingPort {

    @NonNull
    ModelResolution resolve(
            @NonNull String agentId,
            @NonNull ModelRequirement requirement,
            @Nullable ModelRef invocationOverride);

    @NonNull
    ModelResolution resolveForRole(
            @NonNull ModelRole role,
            @NonNull ModelRequirement requirement);

    @NonNull
    ModelResolution resolveForRole(
            @NonNull String agentId,
            @NonNull ModelRole role,
            @NonNull ModelRequirement requirement,
            @Nullable ModelRef invocationOverride);

    @NonNull
    List<ResolvedModelEndpoint> resolveCandidates(@NonNull ModelRequirement requirement);

    @NonNull
    List<ResolvedModelEndpoint> resolveCandidates(
            @Nullable String agentId,
            @Nullable ModelRole role,
            @NonNull ModelRequirement requirement,
            @Nullable ModelRef invocationOverride);

    @NonNull
    List<ModelCandidate> compatibleModelsFor(
            @NonNull String agentId,
            @NonNull ModelRequirement requirement);

    void recordSuccess(@NonNull ModelRef ref);

    void recordFailure(@NonNull ModelRef ref);

    void recordRateLimit(@NonNull ModelRef ref, long retryAfterMs);

    default void recordRateLimit(@NonNull String endpointKey, long retryAfterMs) {
    }
}
