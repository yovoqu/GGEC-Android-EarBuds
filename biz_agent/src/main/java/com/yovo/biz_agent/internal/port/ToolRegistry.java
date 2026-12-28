package com.yovo.biz_agent.internal.port;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.spi.ToolExecutor;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.model.tool.ToolSpec;

import java.util.List;
import java.util.Set;

/** 公共与外部动态工具注册中心（支持命名空间隔离与响应式变更推送）。 */
public interface ToolRegistry {

    String DEFAULT_OWNER = "global";

    @NonNull
    AgentSubscription register(@NonNull ToolExecutor executor);

    @NonNull
    default AgentSubscription register(@NonNull String ownerId, @NonNull ToolExecutor executor) {
        return register(executor);
    }

    @NonNull
    default AgentSubscription replaceOwnerTools(@NonNull String ownerId, @NonNull List<ToolExecutor> executors) {
        unregisterOwner(ownerId);
        List<AgentSubscription> subs = new java.util.ArrayList<>(executors.size());
        for (ToolExecutor exec : executors) {
            subs.add(register(ownerId, exec));
        }
        return () -> unregisterOwner(ownerId);
    }

    default void unregisterOwner(@NonNull String ownerId) {
    }

    @NonNull
    default AgentSubscription addChangeListener(@NonNull Runnable listener) {
        return () -> {
        };
    }

    @Nullable
    ToolExecutor find(@NonNull String name);

    @NonNull
    List<ToolExecutor> resolveFor(@NonNull ToolPolicy policy, @NonNull List<ToolExecutor> privateTools);

    @NonNull
    default List<ToolExecutor> resolveFor(
            @NonNull ToolPolicy policy,
            @NonNull List<ToolExecutor> privateTools,
            @NonNull Set<ModelCapability> modelCapabilities) {
        List<ToolExecutor> candidates = resolveFor(policy, privateTools);
        List<ToolExecutor> filtered = new java.util.ArrayList<>(candidates.size());
        for (ToolExecutor exec : candidates) {
            if (modelCapabilities.containsAll(exec.spec().requiredModelCapabilities())) {
                filtered.add(exec);
            }
        }
        return List.copyOf(filtered);
    }

    @NonNull
    List<ToolSpec> listAllSpecs();
}
