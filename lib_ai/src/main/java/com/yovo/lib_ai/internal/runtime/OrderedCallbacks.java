package com.yovo.lib_ai.internal.runtime;

import com.yovo.lib_ai.internal.common.diagnostics.YoAiLogger;

import java.util.ArrayDeque;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;

/**
 * 把监听器回调按提交顺序排到指定执行器上。执行器是多线程时仍然保持顺序。
 */
public final class OrderedCallbacks {

    private static final String TAG = "OrderedCallbacks";

    private final Executor executor;
    private final Object lock = new Object();
    private final ArrayDeque<Runnable> queue = new ArrayDeque<>();
    private boolean draining;

    public OrderedCallbacks(Executor executor) {
        this.executor = executor;
    }

    public void submit(Runnable task) {
        synchronized (lock) {
            queue.add(task);
            if (draining) {
                return;
            }
            draining = true;
        }
        try {
            executor.execute(this::drain);
        } catch (RejectedExecutionException ex) {
            synchronized (lock) {
                draining = false;
            }
            YoAiLogger.w(TAG, "Callback executor rejected task; resetting draining state", ex);
        } catch (RuntimeException | Error ex) {
            synchronized (lock) {
                draining = false;
            }
            throw ex;
        }
    }

    private void drain() {
        boolean exitedNormally = false;
        try {
            while (true) {
                Runnable task;
                synchronized (lock) {
                    task = queue.poll();
                    if (task == null) {
                        draining = false;
                        exitedNormally = true;
                        return;
                    }
                }
                try {
                    task.run();
                } catch (RuntimeException ex) {
                    YoAiLogger.w(TAG, "Listener callback failed; continuing queue", ex);
                }
            }
        } finally {
            if (!exitedNormally) {
                boolean reschedule;
                synchronized (lock) {
                    reschedule = !queue.isEmpty();
                    if (!reschedule) {
                        draining = false;
                    }
                }
                if (reschedule) {
                    try {
                        executor.execute(this::drain);
                    } catch (RejectedExecutionException ex) {
                        synchronized (lock) {
                            draining = false;
                        }
                        YoAiLogger.w(TAG, "Failed to reschedule drain after abnormal exit", ex);
                    }
                }
            }
        }
    }
}
