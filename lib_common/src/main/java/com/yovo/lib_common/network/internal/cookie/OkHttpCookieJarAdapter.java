package com.yovo.lib_common.network.internal.cookie;

import androidx.annotation.NonNull;

import com.yovo.lib_common.network.api.NetworkCookieStore;
import com.yovo.lib_common.network.model.NetworkCookie;

import java.util.ArrayList;
import java.util.List;

import okhttp3.Cookie;
import okhttp3.CookieJar;
import okhttp3.HttpUrl;

/**
 * OkHttp CookieJar ↔ {@link NetworkCookieStore} 适配器。
 */
public final class OkHttpCookieJarAdapter implements CookieJar {

    private final NetworkCookieStore store;

    public OkHttpCookieJarAdapter(@NonNull NetworkCookieStore store) {
        this.store = store;
    }

    @Override
    public void saveFromResponse(@NonNull HttpUrl url, @NonNull List<Cookie> cookies) {
        List<NetworkCookie> converted = new ArrayList<>(cookies.size());
        for (Cookie c : cookies) {
            converted.add(new NetworkCookie(
                    c.name(),
                    c.value(),
                    c.expiresAt(),
                    c.domain(),
                    c.path(),
                    c.secure(),
                    c.httpOnly(),
                    c.persistent(),
                    c.hostOnly()));
        }
        store.saveFromResponse(url.toString(), converted);
    }

    @NonNull
    @Override
    public List<Cookie> loadForRequest(@NonNull HttpUrl url) {
        List<NetworkCookie> stored = store.loadForRequest(url.toString());
        List<Cookie> result = new ArrayList<>(stored.size());
        for (NetworkCookie c : stored) {
            Cookie.Builder builder = new Cookie.Builder()
                    .name(c.name())
                    .value(c.value())
                    .expiresAt(c.expiresAtMillis())
                    .path(c.path());
            if (c.hostOnly()) {
                builder.hostOnlyDomain(c.domain());
            } else {
                builder.domain(c.domain());
            }
            if (c.secure()) {
                builder.secure();
            }
            if (c.httpOnly()) {
                builder.httpOnly();
            }
            result.add(builder.build());
        }
        return result;
    }
}
