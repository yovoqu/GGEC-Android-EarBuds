package com.yovo.lib_ai.provider.lib_common.network;

import androidx.annotation.NonNull;

import java.util.Map;
import java.util.function.Consumer;

/**
 * lib_ai 内部唯一统一网络端口。
 */
public interface AiNetworkPort extends AutoCloseable {

    @FunctionalInterface
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    @NonNull
    AiHttpResponse execute(@NonNull AiHttpRequest request);

    @NonNull
    AiHttpResponse streamSse(@NonNull AiHttpRequest request, @NonNull Consumer<AiSseEvent> consumer);

    @NonNull
    AiWebSocket openWebSocket(
            @NonNull String url,
            @NonNull Map<String, String> headers,
            @NonNull AiWebSocketListener listener);

    @NonNull
    AiWebSocket connectWebSocket(
            @NonNull String url,
            @NonNull Map<String, String> headers,
            @NonNull AiWebSocketListener listener,
            long connectTimeoutMillis);

    /**
     * 派生共享底层连接池的子端口，允许独立覆盖超时与重试策略。
     */
    @NonNull
    AiNetworkPort derive(
            long connectTimeoutMillis,
            long readTimeoutMillis,
            long writeTimeoutMillis,
            int maxRetries,
            long initialRetryDelayMillis,
            long maxRetryDelayMillis,
            boolean retryOnTimeout);

    @Override
    void close();
}
