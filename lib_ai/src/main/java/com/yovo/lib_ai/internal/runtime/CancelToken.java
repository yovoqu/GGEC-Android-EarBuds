package com.yovo.lib_ai.internal.runtime;

import androidx.annotation.NonNull;

import com.yovo.lib_ai.internal.common.diagnostics.YoAiLogger;
import com.yovo.lib_ai.provider.lib_common.network.AiCancellation;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 调用方取消和客户端关闭共用的协作开关。
 */
public final class CancelToken implements AiCancellation {

    private static final String TAG = "CancelToken";

    private final AtomicBoolean cancelled = new AtomicBoolean();
    private final Object lock = new Object();
    private List<Runnable> listeners;

    public void cancel() {
        if (!cancelled.compareAndSet(false, true)) {
            return;
        }
        List<Runnable> snapshot;
        synchronized (lock) {
            snapshot = listeners;
            listeners = null;
        }
        if (snapshot != null) {
            for (Runnable listener : snapshot) {
                runSafely(listener);
            }
        }
    }

    @Override
    public boolean isCancelled() {
        return cancelled.get();
    }

    @Override
    public void onCancel(@NonNull Runnable action) {
        Objects.requireNonNull(action, "action");
        boolean runNow = false;
        synchronized (lock) {
            if (cancelled.get()) {
                runNow = true;
            } else {
                if (listeners == null) {
                    listeners = new ArrayList<>(2);
                }
                listeners.add(action);
            }
        }
        if (runNow) {
            runSafely(action);
        }
    }

    private static void runSafely(@NonNull Runnable action) {
        try {
            action.run();
        } catch (RuntimeException ex) {
            YoAiLogger.w(TAG, "Cancel listener threw; ignoring", ex);
        }
    }
}
