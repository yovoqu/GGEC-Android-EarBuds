package com.yovo.lib_common.network.internal.core;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.network.model.NetworkClientConfig;

/**
 * 网络域的装配持有者：唯一保存当前安装的 {@link NetworkCore} 实例，
 * 自身不含静态可写字段（同 DownloadInstallation 模式）。
 */
public final class NetworkInstallation {

    private final Object lock = new Object();

    @Nullable
    private NetworkCore core;

    public NetworkInstallation() {
    }

    public void install(@NonNull NetworkClientConfig config) {
        synchronized (lock) {
            NetworkCore previous = core;
            core = null;
            if (previous != null) {
                previous.shutdown();
            }
            core = NetworkCore.create(config);
        }
    }

    public boolean installIfNeeded(@NonNull NetworkClientConfig config) {
        synchronized (lock) {
            if (core != null) {
                return false;
            }
            core = NetworkCore.create(config);
            return true;
        }
    }

    public boolean isInitialized() {
        synchronized (lock) {
            return core != null;
        }
    }

    @NonNull
    public NetworkCore require() {
        NetworkCore local;
        synchronized (lock) {
            local = core;
        }
        if (local == null) {
            throw new IllegalStateException("YoNetwork is not initialized. Call YoNetwork.init() first.");
        }
        return local;
    }

    public void shutdown() {
        NetworkCore previous;
        synchronized (lock) {
            previous = core;
            core = null;
        }
        if (previous != null) {
            previous.shutdown();
        }
    }
}
