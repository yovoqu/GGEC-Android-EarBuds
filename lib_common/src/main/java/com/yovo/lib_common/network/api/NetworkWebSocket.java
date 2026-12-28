package com.yovo.lib_common.network.api;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * WebSocket 会话句柄。
 */
public interface NetworkWebSocket extends AutoCloseable {

    boolean sendText(@NonNull String text);

    boolean sendBinary(@NonNull byte[] bytes);

    boolean close(int code, @Nullable String reason);

    void cancel();

    long queueSize();

    @Override
    void close();
}
