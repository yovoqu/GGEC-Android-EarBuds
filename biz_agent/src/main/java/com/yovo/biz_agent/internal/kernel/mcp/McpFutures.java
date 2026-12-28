package com.yovo.biz_agent.internal.kernel.mcp;

import androidx.annotation.NonNull;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * 兼容 Android minSdk 29（API 24+）的 {@link CompletableFuture} 辅助工具，
 * 避免依赖仅在 API 31 引入的 {@code CompletableFuture.failedFuture}。
 */
public final class McpFutures {

    private McpFutures() {
    }

    @NonNull
    public static <T> CompletableFuture<T> failed(@NonNull Throwable error) {
        Objects.requireNonNull(error, "error");
        CompletableFuture<T> future = new CompletableFuture<>();
        future.completeExceptionally(error);
        return future;
    }
}
