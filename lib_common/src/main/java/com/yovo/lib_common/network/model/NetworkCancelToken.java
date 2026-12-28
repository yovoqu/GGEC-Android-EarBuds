package com.yovo.lib_common.network.model;

import androidx.annotation.NonNull;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 线程安全的协作式取消令牌。
 * 调用 {@link #cancel()} 后，已注册及后续注册的回调都会立即执行一次。
 */
public final class NetworkCancelToken {

    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final Object lock = new Object();
    private final List<Runnable> listeners = new ArrayList<>();

    public boolean isCancelled() {
        return cancelled.get();
    }

    public void cancel() {
        if (!cancelled.compareAndSet(false, true)) {
            return;
        }
        List<Runnable> snapshot;
        synchronized (lock) {
            snapshot = new ArrayList<>(listeners);
            listeners.clear();
        }
        for (Runnable listener : snapshot) {
            try {
                listener.run();
            } catch (RuntimeException ignored) {
                // Keep notifying remaining cancellation listeners.
            }
        }
    }

    public void onCancel(@NonNull Runnable listener) {
        Objects.requireNonNull(listener, "listener");
        boolean runNow;
        synchronized (lock) {
            runNow = cancelled.get();
            if (!runNow) {
                listeners.add(listener);
            }
        }
        if (runNow) {
            listener.run();
        }
    }
}
