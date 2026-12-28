package com.yovo.biz_agent.internal.kernel.core;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.port.SubAgentPort;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 结构化并发取消树：
 * <ul>
 *   <li>父级 {@link #cancel(String)} 时同步原子级联取消所有在途流、工具句柄、子代理与定时器；</li>
 *   <li>线程安全、幂等，首次取消原因生效；</li>
 *   <li>子 Scope 在取消或正常 {@link #close()} 时自动从父节点卸载，杜绝长生命周期会话内存泄漏。</li>
 * </ul>
 */
public final class CancellationScope implements SubAgentPort.CancellationNode, AutoCloseable {

    private final String name;
    @Nullable
    private final CancellationScope parent;
    private final Object lock = new Object();

    private final List<CancelableEntry> cancelables = new ArrayList<>();
    private final Set<CancellationScope> children =
            Collections.newSetFromMap(new IdentityHashMap<>());

    private volatile boolean cancelled;
    @Nullable
    private volatile String reason;

    private static final class CancelableEntry {
        final Runnable action;
        boolean active = true;

        CancelableEntry(@NonNull Runnable action) {
            this.action = action;
        }
    }

    private CancellationScope(@NonNull String name, @Nullable CancellationScope parent) {
        this.name = Objects.requireNonNull(name, "name");
        this.parent = parent;
    }

    @NonNull
    public static CancellationScope root(@NonNull String name) {
        Objects.requireNonNull(name, "name");
        return new CancellationScope(name, null);
    }

    @NonNull
    public String name() {
        return name;
    }

    @Override
    public boolean isCancelled() {
        return cancelled;
    }

    @Nullable
    @Override
    public String cancellationReason() {
        return reason;
    }

    /** 派生子取消作用域；若当前父作用域已取消，则立即返回已取消状态的子作用域而不挂载。 */
    @NonNull
    public CancellationScope createChild(@NonNull String childName) {
        Objects.requireNonNull(childName, "childName");
        CancellationScope child = new CancellationScope(childName, this);
        boolean alreadyCancelled;
        String parentReason;
        synchronized (lock) {
            alreadyCancelled = this.cancelled;
            parentReason = this.reason;
            if (!alreadyCancelled) {
                children.add(child);
            }
        }
        if (alreadyCancelled) {
            child.cancelInternal(parentReason, false);
        }
        return child;
    }

    /** 注册可取消动作；若作用域已取消则立即同步执行；返回句柄可用于正常完成时反注册防泄漏。 */
    @NonNull
    @Override
    public AgentSubscription registerCancelable(@NonNull Runnable cancelAction) {
        Objects.requireNonNull(cancelAction, "cancelAction");
        CancelableEntry entry = new CancelableEntry(cancelAction);
        boolean invokeImmediately;
        synchronized (lock) {
            if (cancelled) {
                invokeImmediately = true;
            } else {
                cancelables.add(entry);
                invokeImmediately = false;
            }
        }
        if (invokeImmediately) {
            safeInvoke(cancelAction);
            return AgentSubscription.NO_OP;
        }
        return () -> {
            synchronized (lock) {
                if (entry.active) {
                    entry.active = false;
                    cancelables.remove(entry);
                }
            }
        };
    }

    /** 注册 {@link AutoCloseable} 资源以便在取消时同步关闭（避免与 {@link Runnable} Lambda 产生重载歧义）。 */
    @NonNull
    public AgentSubscription registerCloseable(@NonNull AutoCloseable closeable) {
        Objects.requireNonNull(closeable, "closeable");
        return registerCancelable(() -> {
            try {
                closeable.close();
            } catch (Exception ignored) {
                // 取消清理路径保持隔离，不阻断其他同级句柄释放
            }
        });
    }

    /** 同步原子取消本作用域及全部子作用域与已注册句柄（幂等）。 */
    public void cancel(@Nullable String cancelReason) {
        String normalized = (cancelReason == null || cancelReason.isBlank()) ? "cancelled" : cancelReason;
        cancelInternal(normalized, true);
    }

    /** 正常执行结束时将自身从父作用域卸载，避免父节点持有已完成子节点导致内存泄漏。 */
    @Override
    public void close() {
        if (parent != null) {
            parent.detachChild(this);
        }
        synchronized (lock) {
            cancelables.clear();
        }
    }

    public int activeChildCount() {
        synchronized (lock) {
            return children.size();
        }
    }

    public int activeCancelableCount() {
        synchronized (lock) {
            return cancelables.size();
        }
    }

    private void cancelInternal(@Nullable String cancelReason, boolean detachFromParent) {
        List<CancelableEntry> toInvoke;
        List<CancellationScope> childrenToCancel;
        synchronized (lock) {
            if (cancelled) {
                return;
            }
            cancelled = true;
            reason = cancelReason;
            toInvoke = new ArrayList<>(cancelables);
            cancelables.clear();
            childrenToCancel = new ArrayList<>(children);
            children.clear();
        }

        if (detachFromParent && parent != null) {
            parent.detachChild(this);
        }

        // 先级联通知子作用域，再逆序释放本级已注册句柄（保证结构化并发收口顺序）
        for (CancellationScope child : childrenToCancel) {
            child.cancelInternal(cancelReason, false);
        }
        for (int i = toInvoke.size() - 1; i >= 0; i--) {
            CancelableEntry entry = toInvoke.get(i);
            if (entry.active) {
                entry.active = false;
                safeInvoke(entry.action);
            }
        }
    }

    private void detachChild(@NonNull CancellationScope child) {
        synchronized (lock) {
            children.remove(child);
        }
    }

    private static void safeInvoke(@NonNull Runnable action) {
        try {
            action.run();
        } catch (RuntimeException ignored) {
            // 单一取消回调异常绝不阻断其余资源与子作用域取消
        }
    }
}
