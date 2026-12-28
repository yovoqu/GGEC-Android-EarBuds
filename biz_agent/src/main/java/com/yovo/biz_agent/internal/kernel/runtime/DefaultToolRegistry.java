package com.yovo.biz_agent.internal.kernel.runtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.port.ToolRegistry;
import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.ToolExecutor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * 公共与外部动态工具注册中心实现：
 * <ul>
 *   <li>按 {@code ownerId} 命名空间分桶存储，杜绝多终端/多插件动态上下线互相覆盖；</li>
 *   <li>任意增删改均在锁外广播 {@link Runnable} 变更通知，驱动活连接动态同步远端工具清单。</li>
 * </ul>
 */
public final class DefaultToolRegistry implements ToolRegistry {

    private final Map<String, Map<String, ToolExecutor>> owners = new LinkedHashMap<>();
    private final CopyOnWriteArrayList<Runnable> changeListeners = new CopyOnWriteArrayList<>();

    @NonNull
    @Override
    public AgentSubscription register(@NonNull ToolExecutor executor) {
        return register(DEFAULT_OWNER, executor);
    }

    @NonNull
    @Override
    public AgentSubscription register(@NonNull String ownerId, @NonNull ToolExecutor executor) {
        Objects.requireNonNull(ownerId, "ownerId");
        Objects.requireNonNull(executor, "executor");
        String normalizedOwner = normalizeOwner(ownerId);
        String name = executor.spec().name();
        synchronized (this) {
            owners.computeIfAbsent(normalizedOwner, k -> new LinkedHashMap<>()).put(name, executor);
        }
        notifyChanged();
        return () -> {
            boolean removed = false;
            synchronized (DefaultToolRegistry.this) {
                Map<String, ToolExecutor> bucket = owners.get(normalizedOwner);
                if (bucket != null && bucket.get(name) == executor) {
                    bucket.remove(name);
                    if (bucket.isEmpty()) {
                        owners.remove(normalizedOwner);
                    }
                    removed = true;
                }
            }
            if (removed) {
                notifyChanged();
            }
        };
    }

    @NonNull
    @Override
    public AgentSubscription replaceOwnerTools(
            @NonNull String ownerId,
            @NonNull List<ToolExecutor> executors) {
        Objects.requireNonNull(ownerId, "ownerId");
        Objects.requireNonNull(executors, "executors");
        String normalizedOwner = normalizeOwner(ownerId);
        Map<String, ToolExecutor> nextBucket = new LinkedHashMap<>();
        for (ToolExecutor exec : executors) {
            if (exec != null) {
                nextBucket.put(exec.spec().name(), exec);
            }
        }
        boolean changed;
        synchronized (this) {
            Map<String, ToolExecutor> prev = owners.get(normalizedOwner);
            if (nextBucket.isEmpty()) {
                changed = (prev != null && !prev.isEmpty());
                owners.remove(normalizedOwner);
            } else {
                changed = !sameToolSet(prev, nextBucket);
                owners.put(normalizedOwner, nextBucket);
            }
        }
        if (changed) {
            notifyChanged();
        }
        return () -> unregisterOwner(normalizedOwner);
    }

    @Override
    public void unregisterOwner(@NonNull String ownerId) {
        Objects.requireNonNull(ownerId, "ownerId");
        String normalizedOwner = normalizeOwner(ownerId);
        boolean removed;
        synchronized (this) {
            Map<String, ToolExecutor> prev = owners.remove(normalizedOwner);
            removed = prev != null && !prev.isEmpty();
        }
        if (removed) {
            notifyChanged();
        }
    }

    @NonNull
    @Override
    public AgentSubscription addChangeListener(@NonNull Runnable listener) {
        Objects.requireNonNull(listener, "listener");
        changeListeners.addIfAbsent(listener);
        return () -> changeListeners.remove(listener);
    }

    @Nullable
    @Override
    public synchronized ToolExecutor find(@NonNull String name) {
        for (Map<String, ToolExecutor> bucket : owners.values()) {
            ToolExecutor found = bucket.get(name);
            if (found != null) {
                return found;
            }
        }
        return null;
    }

    @NonNull
    @Override
    public synchronized List<ToolExecutor> resolveFor(
            @NonNull ToolPolicy policy,
            @NonNull List<ToolExecutor> privateTools) {
        Map<String, ToolExecutor> resolved = new LinkedHashMap<>();
        for (Map<String, ToolExecutor> bucket : owners.values()) {
            for (ToolExecutor exec : bucket.values()) {
                if (policy.allows(exec.spec())) {
                    resolved.put(exec.spec().name(), exec);
                }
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
        Map<String, ToolSpec> specs = new LinkedHashMap<>();
        for (Map<String, ToolExecutor> bucket : owners.values()) {
            for (ToolExecutor exec : bucket.values()) {
                specs.put(exec.spec().name(), exec.spec());
            }
        }
        return List.copyOf(new ArrayList<>(specs.values()));
    }

    private void notifyChanged() {
        for (Runnable listener : changeListeners) {
            try {
                listener.run();
            } catch (RuntimeException ignored) {
            }
        }
    }

    @NonNull
    private static String normalizeOwner(@NonNull String raw) {
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? DEFAULT_OWNER : trimmed;
    }

    private static boolean sameToolSet(
            @Nullable Map<String, ToolExecutor> a,
            @NonNull Map<String, ToolExecutor> b) {
        if (a == null || a.size() != b.size()) {
            return false;
        }
        for (Map.Entry<String, ToolExecutor> entry : b.entrySet()) {
            ToolExecutor prev = a.get(entry.getKey());
            if (prev == null || !prev.spec().equals(entry.getValue().spec())) {
                return false;
            }
        }
        return true;
    }
}
