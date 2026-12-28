package com.yovo.lib_common.network.internal.core;

import androidx.annotation.NonNull;

import com.yovo.lib_common.network.api.NetworkClient;
import com.yovo.lib_common.network.model.NetworkClientConfig;

/**
 * 网络域核心实例，无任何静态可写字段（遵循 NoStaticAssemblyStateTest）。
 */
public final class NetworkCore {

    private final OkHttpNetworkClient defaultClient;

    private NetworkCore(@NonNull NetworkClientConfig config) {
        this.defaultClient = new OkHttpNetworkClient(config);
    }

    @NonNull
    public static NetworkCore create(@NonNull NetworkClientConfig config) {
        return new NetworkCore(config);
    }

    @NonNull
    public NetworkClient client() {
        return defaultClient;
    }

    public void shutdown() {
        defaultClient.close();
    }
}
