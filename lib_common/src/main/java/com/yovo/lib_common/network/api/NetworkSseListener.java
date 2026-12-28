package com.yovo.lib_common.network.api;

import androidx.annotation.NonNull;

import com.yovo.lib_common.network.model.NetworkException;
import com.yovo.lib_common.network.model.NetworkHeaders;
import com.yovo.lib_common.network.model.NetworkSseEvent;

/**
 * SSE（Server-Sent Events）流监听器。
 */
public interface NetworkSseListener {

    default void onOpen(int statusCode, @NonNull NetworkHeaders headers) {
    }

    void onEvent(@NonNull NetworkSseEvent event);

    default void onFailure(@NonNull NetworkException error) {
    }

    default void onClosed() {
    }
}
