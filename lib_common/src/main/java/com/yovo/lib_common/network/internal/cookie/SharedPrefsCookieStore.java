package com.yovo.lib_common.network.internal.cookie;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.network.api.NetworkCookieStore;
import com.yovo.lib_common.network.model.NetworkCookie;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 基于 SharedPreferences 的持久化 Cookie 存储（参考 PersistentCookieJar 思路，
 * 改用 Base64 安全分隔格式替代 Java ObjectInputStream 反序列化）。
 */
public final class SharedPrefsCookieStore implements NetworkCookieStore {

    private static final String DEFAULT_PREFS_NAME = "yo_network_cookies";

    private final SharedPreferences prefs;
    private final Map<String, NetworkCookie> cache = new LinkedHashMap<>();

    public SharedPrefsCookieStore(@NonNull Context context, @Nullable String storeName) {
        String name = (storeName == null || storeName.isBlank()) ? DEFAULT_PREFS_NAME : storeName;
        this.prefs = context.getApplicationContext().getSharedPreferences(name, Context.MODE_PRIVATE);
        loadFromPrefs();
    }

    @Override
    public synchronized void saveFromResponse(@NonNull String url, @NonNull List<NetworkCookie> incoming) {
        long now = System.currentTimeMillis();
        SharedPreferences.Editor editor = prefs.edit();
        boolean dirty = false;
        for (NetworkCookie cookie : incoming) {
            String key = cookie.identityKey();
            if (cookie.isExpired(now)) {
                cache.remove(key);
                editor.remove(key);
                dirty = true;
            } else {
                cache.put(key, cookie);
                if (cookie.persistent()) {
                    editor.putString(key, encode(cookie));
                    dirty = true;
                }
            }
        }
        if (dirty) {
            editor.apply();
        }
    }

    @NonNull
    @Override
    public synchronized List<NetworkCookie> loadForRequest(@NonNull String url) {
        long now = System.currentTimeMillis();
        List<NetworkCookie> result = new ArrayList<>();
        List<String> expiredKeys = null;
        Iterator<Map.Entry<String, NetworkCookie>> it = cache.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, NetworkCookie> entry = it.next();
            NetworkCookie cookie = entry.getValue();
            if (cookie.isExpired(now)) {
                it.remove();
                if (cookie.persistent()) {
                    if (expiredKeys == null) {
                        expiredKeys = new ArrayList<>();
                    }
                    expiredKeys.add(entry.getKey());
                }
            } else if (cookie.matches(url)) {
                result.add(cookie);
            }
        }
        if (expiredKeys != null) {
            SharedPreferences.Editor editor = prefs.edit();
            for (String key : expiredKeys) {
                editor.remove(key);
            }
            editor.apply();
        }
        return result;
    }

    @Override
    public synchronized void clearSession() {
        cache.clear();
        loadFromPrefs();
    }

    @Override
    public synchronized void clearAll() {
        cache.clear();
        prefs.edit().clear().apply();
    }

    private void loadFromPrefs() {
        long now = System.currentTimeMillis();
        Map<String, ?> all = prefs.getAll();
        for (Map.Entry<String, ?> entry : all.entrySet()) {
            if (entry.getValue() instanceof String raw) {
                NetworkCookie cookie = decode(raw);
                if (cookie != null && !cookie.isExpired(now)) {
                    cache.put(cookie.identityKey(), cookie);
                }
            }
        }
    }

    @NonNull
    private static String encode(@NonNull NetworkCookie c) {
        return b64(c.name()) + '\t'
                + b64(c.value()) + '\t'
                + c.expiresAtMillis() + '\t'
                + b64(c.domain()) + '\t'
                + b64(c.path()) + '\t'
                + (c.secure() ? '1' : '0') + '\t'
                + (c.httpOnly() ? '1' : '0') + '\t'
                + (c.persistent() ? '1' : '0') + '\t'
                + (c.hostOnly() ? '1' : '0');
    }

    @Nullable
    private static NetworkCookie decode(@NonNull String raw) {
        String[] parts = raw.split("\t", -1);
        if (parts.length != 9) {
            return null;
        }
        try {
            return new NetworkCookie(
                    unb64(parts[0]),
                    unb64(parts[1]),
                    Long.parseLong(parts[2]),
                    unb64(parts[3]),
                    unb64(parts[4]),
                    "1".equals(parts[5]),
                    "1".equals(parts[6]),
                    "1".equals(parts[7]),
                    "1".equals(parts[8]));
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    @NonNull
    private static String b64(@NonNull String text) {
        return Base64.encodeToString(text.getBytes(StandardCharsets.UTF_8), Base64.NO_WRAP);
    }

    @NonNull
    private static String unb64(@NonNull String encoded) {
        return new String(Base64.decode(encoded, Base64.NO_WRAP), StandardCharsets.UTF_8);
    }
}
