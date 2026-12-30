package com.yovo.lib_ai.provider.lib_common.network;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * 统一 WebSocket 会话句柄。
 */
public interface AiWebSocket extends AutoCloseable {

    boolean sendText(@NonNull String text);

    boolean close(int code, @Nullable String reason);

    void cancel();

    default long queueSize() {
        return 0L;
    }

    @Override
    void close();
}
