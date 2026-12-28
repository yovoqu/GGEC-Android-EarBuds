package com.yovo.lib_common.network.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * 不可变请求缓存策略。
 */
public final class NetworkCachePolicy {

    private static final NetworkCachePolicy NO_CACHE =
            new NetworkCachePolicy(NetworkCacheMode.NO_CACHE, null, 0L);
    private static final NetworkCachePolicy HTTP_STANDARD =
            new NetworkCachePolicy(NetworkCacheMode.HTTP_STANDARD, null, 0L);

    private final NetworkCacheMode mode;
    @Nullable
    private final String cacheKey;
    private final long ttlMillis;

    public NetworkCachePolicy(
            @NonNull NetworkCacheMode mode,
            @Nullable String cacheKey,
            long ttlMillis) {
        this.mode = Objects.requireNonNull(mode, "mode");
        this.cacheKey = (cacheKey == null || cacheKey.isBlank()) ? null : cacheKey;
        this.ttlMillis = Math.max(0L, ttlMillis);
    }

    @NonNull
    public static NetworkCachePolicy noCache() {
        return NO_CACHE;
    }

    @NonNull
    public static NetworkCachePolicy httpStandard() {
        return HTTP_STANDARD;
    }

    @NonNull
    public static NetworkCachePolicy cacheFirst(long ttlMillis) {
        return new NetworkCachePolicy(NetworkCacheMode.CACHE_FIRST_ELSE_NETWORK, null, ttlMillis);
    }

    @NonNull
    public static NetworkCachePolicy networkElseCache(long ttlMillis) {
        return new NetworkCachePolicy(NetworkCacheMode.NETWORK_ELSE_CACHE, null, ttlMillis);
    }

    @NonNull
    public static NetworkCachePolicy cacheOnly(@Nullable String cacheKey) {
        return new NetworkCachePolicy(NetworkCacheMode.CACHE_ONLY, cacheKey, 0L);
    }

    @NonNull
    public NetworkCacheMode mode() {
        return mode;
    }

    @Nullable
    public String cacheKey() {
        return cacheKey;
    }

    public long ttlMillis() {
        return ttlMillis;
    }
}
