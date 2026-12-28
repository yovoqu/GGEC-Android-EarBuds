package com.yovo.lib_common.network.internal.cache;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.network.api.NetworkCacheStore;
import com.yovo.lib_common.network.model.NetworkCacheEntry;
import com.yovo.lib_common.network.model.NetworkCacheMode;
import com.yovo.lib_common.network.model.NetworkCachePolicy;
import com.yovo.lib_common.network.model.NetworkErrorKind;
import com.yovo.lib_common.network.model.NetworkException;
import com.yovo.lib_common.network.model.NetworkRequest;
import com.yovo.lib_common.network.model.NetworkResponse;

/**
 * 应用层缓存策略执行器（参考 OkGo / EasyHttp）。
 */
public final class CacheStrategyExecutor {

    @FunctionalInterface
    public interface NetworkFetcher {
        @NonNull
        NetworkResponse fetch();
    }

    @Nullable
    private final NetworkCacheStore store;

    public CacheStrategyExecutor(@Nullable NetworkCacheStore store) {
        this.store = store;
    }

    @NonNull
    public NetworkResponse execute(
            @NonNull NetworkRequest request,
            @NonNull String resolvedUrl,
            @NonNull NetworkFetcher fetcher) {
        NetworkCachePolicy policy = request.cachePolicy();
        NetworkCacheMode mode = policy.mode();
        if (store == null || request.streamResponse()
                || mode == NetworkCacheMode.NO_CACHE
                || mode == NetworkCacheMode.HTTP_STANDARD) {
            return fetcher.fetch();
        }
        String key = policy.cacheKey() != null ? policy.cacheKey() : defaultKey(request, resolvedUrl);
        long now = System.currentTimeMillis();
        return switch (mode) {
            case CACHE_ONLY -> {
                NetworkCacheEntry entry = store.get(key);
                if (entry == null) {
                    throw new NetworkException(
                            NetworkErrorKind.IO, "Cache miss for key: " + key, null, 0, null, null, null, resolvedUrl);
                }
                yield toResponse(resolvedUrl, entry);
            }
            case CACHE_FIRST_ELSE_NETWORK -> {
                NetworkCacheEntry entry = store.get(key);
                if (entry != null && !entry.isExpired(now)) {
                    yield toResponse(resolvedUrl, entry);
                }
                NetworkResponse response = fetcher.fetch();
                saveIfCacheable(key, response, policy, now);
                yield response;
            }
            case NETWORK_ELSE_CACHE -> {
                try {
                    NetworkResponse response = fetcher.fetch();
                    if (response.isSuccessful()) {
                        saveIfCacheable(key, response, policy, now);
                        yield response;
                    }
                    NetworkCacheEntry fallback = store.get(key);
                    if (fallback != null) {
                        response.closeQuietly();
                        yield toResponse(resolvedUrl, fallback);
                    }
                    yield response;
                } catch (NetworkException exception) {
                    if (exception.isCancelled()) {
                        throw exception;
                    }
                    NetworkCacheEntry fallback = store.get(key);
                    if (fallback != null) {
                        yield toResponse(resolvedUrl, fallback);
                    }
                    throw exception;
                }
            }
            default -> fetcher.fetch();
        };
    }

    private void saveIfCacheable(
            @NonNull String key,
            @NonNull NetworkResponse response,
            @NonNull NetworkCachePolicy policy,
            long now) {
        if (store == null || !response.isSuccessful() || response.bodyStream() != null) {
            return;
        }
        long expiresAt = policy.ttlMillis() > 0L ? now + policy.ttlMillis() : 0L;
        store.put(key, new NetworkCacheEntry(
                response.statusCode(),
                response.statusMessage(),
                response.headers(),
                response.bodyBytes(),
                now,
                expiresAt));
    }

    @NonNull
    private static NetworkResponse toResponse(@NonNull String url, @NonNull NetworkCacheEntry entry) {
        return new NetworkResponse(
                entry.statusCode(),
                entry.statusMessage(),
                url,
                entry.headers(),
                entry.body(),
                null,
                true,
                "cache",
                null,
                null);
    }

    @NonNull
    private static String defaultKey(@NonNull NetworkRequest request, @NonNull String resolvedUrl) {
        return request.method().name() + ":" + resolvedUrl;
    }
}
