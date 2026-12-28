package com.yovo.lib_common.network.api;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.network.model.NetworkCacheEntry;

/**
 * 应用层响应缓存存储端口。
 */
public interface NetworkCacheStore {

    @Nullable
    NetworkCacheEntry get(@NonNull String key);

    void put(@NonNull String key, @NonNull NetworkCacheEntry entry);

    void remove(@NonNull String key);

    void clear();
}
