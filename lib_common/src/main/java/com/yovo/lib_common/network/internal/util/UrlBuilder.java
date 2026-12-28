package com.yovo.lib_common.network.internal.util;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Map;

import okhttp3.HttpUrl;

/**
 * URL 查询参数与路径拼接工具。
 */
public final class UrlBuilder {

    private UrlBuilder() {
    }

    @NonNull
    public static String appendQueryParams(@NonNull String url, @Nullable Map<String, String> queryParams) {
        if (queryParams == null || queryParams.isEmpty()) {
            return url;
        }
        HttpUrl parsed = HttpUrl.parse(url);
        if (parsed == null) {
            throw new IllegalArgumentException("Invalid URL: " + url);
        }
        HttpUrl.Builder builder = parsed.newBuilder();
        for (Map.Entry<String, String> entry : queryParams.entrySet()) {
            builder.setQueryParameter(entry.getKey(), entry.getValue());
        }
        return builder.build().toString();
    }

    @NonNull
    public static String joinBaseAndPath(@NonNull String baseUrl, @NonNull String path) {
        String base = baseUrl.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        String relative = path.trim();
        if (relative.isEmpty()) {
            return base;
        }
        if (relative.startsWith("/")) {
            return base + relative;
        }
        return base + "/" + relative;
    }

    @NonNull
    public static String normalizeWebSocketUrl(@NonNull String url) {
        if (url.startsWith("http://")) {
            return "ws://" + url.substring("http://".length());
        }
        if (url.startsWith("https://")) {
            return "wss://" + url.substring("https://".length());
        }
        return url;
    }
}
