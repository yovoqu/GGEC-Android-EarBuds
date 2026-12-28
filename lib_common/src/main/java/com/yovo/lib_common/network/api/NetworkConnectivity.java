package com.yovo.lib_common.network.api;

import androidx.annotation.NonNull;

import com.yovo.lib_common.network.model.NetworkState;

/**
 * 设备网络连接状态监听端口。
 */
public interface NetworkConnectivity extends AutoCloseable {

    interface Listener {
        void onStateChanged(@NonNull NetworkState state);
    }

    @NonNull
    NetworkState currentState();

    boolean isConnected();

    void addListener(@NonNull Listener listener);

    void removeListener(@NonNull Listener listener);

    @Override
    void close();
}
