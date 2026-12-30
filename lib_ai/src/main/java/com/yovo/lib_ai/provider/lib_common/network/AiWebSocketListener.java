package com.yovo.lib_ai.provider.lib_common.network;

import androidx.annotation.NonNull;

/**
 * 统一 WebSocket 回调契约（握手被 HTTP 拒绝时保留状态码）。
 */
public interface AiWebSocketListener {

    default void onOpen(@NonNull AiWebSocket webSocket) {
    }

    default void onTextMessage(@NonNull AiWebSocket webSocket, @NonNull String text) {
    }

    default void onBinaryMessage(@NonNull AiWebSocket webSocket, @NonNull byte[] bytes) {
    }

    default void onClosing(@NonNull AiWebSocket webSocket, int code, @NonNull String reason) {
    }

    default void onClosed(@NonNull AiWebSocket webSocket, int code, @NonNull String reason) {
    }

    default void onFailure(@NonNull AiWebSocket webSocket, int httpStatusCode, @NonNull Throwable cause) {
    }

    default void onFailure(
            @NonNull AiWebSocket webSocket,
            int httpStatusCode,
            long retryAfterMs,
            @NonNull Throwable cause) {
        onFailure(webSocket, httpStatusCode, cause);
    }
}
