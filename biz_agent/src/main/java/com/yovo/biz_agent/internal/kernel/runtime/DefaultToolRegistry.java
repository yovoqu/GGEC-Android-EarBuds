package com.yovo.biz_agent.internal.kernel.runtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.spi.ToolExecutor;
import com.yovo.biz_agent.internal.port.ToolRegistry;
import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.model.tool.ToolSpec;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 公共与外部动态工具注册中心实现（严格按 ToolPolicy 隔离每个 Agent 的可见工具）。 */
public final class DefaultToolRegistry implements ToolRegistry {

    private final Map<String, ToolExecutor> tools = new LinkedHashMap<>();

    @NonNull
    @Override
    public synchronized AgentSubscription register(@NonNull ToolExecutor executor) {
        Objects.requireNonNull(executor, "executor");
        String name = executor.spec().name();
        tools.put(name, executor);
        return () -> {
            synchronized (DefaultToolRegistry.this) {
                if (tools.get(name) == executor) {
                    tools.remove(name);
                }
            }
        };
    }

    @Nullable
    @Override
    public synchronized ToolExecutor find(@NonNull String name) {
        return tools.get(name);
    }

    @NonNull
    @Override
    public synchronized List<ToolExecutor> resolveFor(
            @NonNull ToolPolicy policy,
            @NonNull List<ToolExecutor> privateTools) {
        Map<String, ToolExecutor> resolved = new LinkedHashMap<>();
        for (ToolExecutor exec : tools.values()) {
            if (policy.allows(exec.spec())) {
                resolved.put(exec.spec().name(), exec);
            }
        }
        // 私有特性工具仅对声明它的 Agent 可见，优先级高于同名公共工具
        for (ToolExecutor priv : privateTools) {
            resolved.put(priv.spec().name(), priv);
        }
        return List.copyOf(new ArrayList<>(resolved.values()));
    }

    @NonNull
    @Override
    public synchronized List<ToolSpec> listAllSpecs() {
        List<ToolSpec> specs = new ArrayList<>(tools.size());
        for (ToolExecutor exec : tools.values()) {
            specs.add(exec.spec());
        }
        return List.copyOf(specs);
    }
}
