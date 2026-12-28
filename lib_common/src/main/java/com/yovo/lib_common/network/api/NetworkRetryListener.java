package com.yovo.lib_common.network.api;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.network.model.NetworkRequest;

/**
 * 请求重试事件监听器，用于日志记录、埋点与可观测性。
 */
public interface NetworkRetryListener {

    void onRetry(
            @NonNull NetworkRequest request,
            int attempt,
            int maxRetries,
            long delayMillis,
            int statusCode,
            @Nullable Throwable cause);
}
