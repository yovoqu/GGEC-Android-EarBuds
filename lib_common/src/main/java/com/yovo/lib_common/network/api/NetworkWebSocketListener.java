package com.yovo.lib_common.network.api;

import androidx.annotation.NonNull;

import com.yovo.lib_common.network.model.NetworkException;
import com.yovo.lib_common.network.model.NetworkHeaders;

/**
 * WebSocket 生命周期与消息监听器。
 */
public interface NetworkWebSocketListener {

    default void onOpen(@NonNull NetworkWebSocket webSocket, int statusCode, @NonNull NetworkHeaders headers) {
    }

    default void onTextMessage(@NonNull NetworkWebSocket webSocket, @NonNull String text) {
    }

    default void onBinaryMessage(@NonNull NetworkWebSocket webSocket, @NonNull byte[] bytes) {
    }

    default void onClosing(@NonNull NetworkWebSocket webSocket, int code, @NonNull String reason) {
    }

    default void onClosed(@NonNull NetworkWebSocket webSocket, int code, @NonNull String reason) {
    }

    default void onFailure(@NonNull NetworkWebSocket webSocket, @NonNull NetworkException error) {
    }
}
