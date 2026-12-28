package com.yovo.lib_common.network.internal.cache;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.network.api.NetworkCacheStore;
import com.yovo.lib_common.network.model.NetworkCacheEntry;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 线程安全的 LRU 内存缓存存储（同时限制条目数与总字节数）。
 */
public final class MemoryNetworkCacheStore implements NetworkCacheStore {

    private final int maxEntries;
    private final long maxBytes;
    private final LinkedHashMap<String, NetworkCacheEntry> entries;
    private long currentBytes;

    public MemoryNetworkCacheStore(int maxEntries, long maxBytes) {
        if (maxEntries <= 0) {
            throw new IllegalArgumentException("maxEntries must be > 0");
        }
        if (maxBytes <= 0L) {
            throw new IllegalArgumentException("maxBytes must be > 0");
        }
        this.maxEntries = maxEntries;
        this.maxBytes = maxBytes;
        this.entries = new LinkedHashMap<>(16, 0.75f, true);
    }

    @Nullable
    @Override
    public synchronized NetworkCacheEntry get(@NonNull String key) {
        return entries.get(key);
    }

    @Override
    public synchronized void put(@NonNull String key, @NonNull NetworkCacheEntry entry) {
        long size = entry.byteSize();
        if (size > maxBytes) {
            return;
        }
        NetworkCacheEntry previous = entries.put(key, entry);
        if (previous != null) {
            currentBytes -= previous.byteSize();
        }
        currentBytes += size;
        evictIfNeeded();
    }

    @Override
    public synchronized void remove(@NonNull String key) {
        NetworkCacheEntry removed = entries.remove(key);
        if (removed != null) {
            currentBytes -= removed.byteSize();
        }
    }

    @Override
    public synchronized void clear() {
        entries.clear();
        currentBytes = 0L;
    }

    private void evictIfNeeded() {
        Iterator<Map.Entry<String, NetworkCacheEntry>> iterator = entries.entrySet().iterator();
        while ((entries.size() > maxEntries || currentBytes > maxBytes) && iterator.hasNext()) {
            Map.Entry<String, NetworkCacheEntry> oldest = iterator.next();
            currentBytes -= oldest.getValue().byteSize();
            iterator.remove();
        }
    }
}
