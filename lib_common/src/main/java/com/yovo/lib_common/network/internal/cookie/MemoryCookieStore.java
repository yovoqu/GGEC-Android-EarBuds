package com.yovo.lib_common.network.internal.cookie;

import androidx.annotation.NonNull;

import com.yovo.lib_common.network.api.NetworkCookieStore;
import com.yovo.lib_common.network.model.NetworkCookie;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 内存 Cookie 存储（参考 PersistentCookieJar 的 IdentifiableCookie 去重策略）。
 */
public final class MemoryCookieStore implements NetworkCookieStore {

    private final Map<String, NetworkCookie> cookies = new LinkedHashMap<>();

    @Override
    public synchronized void saveFromResponse(@NonNull String url, @NonNull List<NetworkCookie> incoming) {
        long now = System.currentTimeMillis();
        for (NetworkCookie cookie : incoming) {
            if (cookie.isExpired(now)) {
                cookies.remove(cookie.identityKey());
            } else {
                cookies.put(cookie.identityKey(), cookie);
            }
        }
    }

    @NonNull
    @Override
    public synchronized List<NetworkCookie> loadForRequest(@NonNull String url) {
        long now = System.currentTimeMillis();
        List<NetworkCookie> result = new ArrayList<>();
        Iterator<NetworkCookie> iterator = cookies.values().iterator();
        while (iterator.hasNext()) {
            NetworkCookie cookie = iterator.next();
            if (cookie.isExpired(now)) {
                iterator.remove();
            } else if (cookie.matches(url)) {
                result.add(cookie);
            }
        }
        return result;
    }

    @Override
    public synchronized void clearSession() {
        cookies.values().removeIf(cookie -> !cookie.persistent());
    }

    @Override
    public synchronized void clearAll() {
        cookies.clear();
    }
}
