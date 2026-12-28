package com.yovo.lib_ai.internal.runtime;

import androidx.annotation.NonNull;

import com.yovo.lib_ai.provider.lib_common.network.AiCancellation;

import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 调用方取消和客户端关闭共用的协作开关。
 */
public final class CancelToken implements AiCancellation {

    private final AtomicBoolean cancelled = new AtomicBoolean();
    private volatile Runnable action = () -> {
    };

    public void cancel() {
        cancelled.set(true);
        action.run();
    }

    @Override
    public boolean isCancelled() {
        return cancelled.get();
    }

    @Override
    public void onCancel(@NonNull Runnable action) {
        this.action = action;
        if (cancelled.get()) {
            this.action.run();
        }
    }
}
