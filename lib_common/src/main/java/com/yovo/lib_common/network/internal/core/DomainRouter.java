package com.yovo.lib_common.network.internal.core;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_common.network.internal.util.UrlBuilder;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import okhttp3.HttpUrl;

/**
 * 动态多域名路由器（参考 RetrofitUrlManager）。
 * 支持按 domainName 重写完整 URL 的 scheme/host/port，或拼接相对路径到 baseUrl。
 */
public final class DomainRouter {

    @Nullable
    private volatile String defaultBaseUrl;
    private final ConcurrentHashMap<String, String> domains = new ConcurrentHashMap<>();

    public DomainRouter(@Nullable String defaultBaseUrl, @Nullable Map<String, String> initialDomains) {
        this.defaultBaseUrl = defaultBaseUrl;
        if (initialDomains != null) {
            for (Map.Entry<String, String> entry : initialDomains.entrySet()) {
                if (entry.getKey() != null && entry.getValue() != null && !entry.getValue().isBlank()) {
                    this.domains.put(entry.getKey(), entry.getValue().trim());
                }
            }
        }
    }

    public void putDomain(@NonNull String name, @NonNull String baseUrl) {
        if (name.isBlank() || baseUrl.isBlank()) {
            throw new IllegalArgumentException("domain name and baseUrl must not be blank");
        }
        domains.put(name, baseUrl.trim());
    }

    public void removeDomain(@NonNull String name) {
        domains.remove(name);
    }

    @NonNull
    public Map<String, String> snapshot() {
        return Map.copyOf(domains);
    }

    @Nullable
    public String defaultBaseUrl() {
        return defaultBaseUrl;
    }

    @NonNull
    public String resolve(@NonNull String rawUrl, @Nullable String domainName) {
        String trimmed = rawUrl.trim();
        boolean isAbsolute = isAbsoluteUrl(trimmed);
        if (domainName != null && !domainName.isBlank()) {
            String domainBase = domains.get(domainName);
            if (domainBase != null) {
                if (!isAbsolute) {
                    return UrlBuilder.joinBaseAndPath(domainBase, trimmed);
                }
                return rewriteHost(trimmed, domainBase);
            }
        }
        if (isAbsolute) {
            return trimmed;
        }
        String base = defaultBaseUrl;
        if (base != null && !base.isBlank()) {
            return UrlBuilder.joinBaseAndPath(base, trimmed);
        }
        return trimmed;
    }

    private static boolean isAbsoluteUrl(@NonNull String url) {
        return url.startsWith("http://")
                || url.startsWith("https://")
                || url.startsWith("ws://")
                || url.startsWith("wss://");
    }

    @NonNull
    private static String rewriteHost(@NonNull String originalUrl, @NonNull String domainBaseUrl) {
        String normalizedOriginal = originalUrl.startsWith("ws://")
                ? "http://" + originalUrl.substring(5)
                : (originalUrl.startsWith("wss://") ? "https://" + originalUrl.substring(6) : originalUrl);
        String normalizedDomain = domainBaseUrl.startsWith("ws://")
                ? "http://" + domainBaseUrl.substring(5)
                : (domainBaseUrl.startsWith("wss://") ? "https://" + domainBaseUrl.substring(6) : domainBaseUrl);
        HttpUrl target = HttpUrl.parse(normalizedOriginal);
        HttpUrl domain = HttpUrl.parse(normalizedDomain);
        if (target == null || domain == null) {
            return originalUrl;
        }
        String rewritten = target.newBuilder()
                .scheme(domain.scheme())
                .host(domain.host())
                .port(domain.port())
                .build()
                .toString();
        if (originalUrl.startsWith("ws://") && rewritten.startsWith("http://")) {
            return "ws://" + rewritten.substring(7);
        }
        if (originalUrl.startsWith("wss://") && rewritten.startsWith("https://")) {
            return "wss://" + rewritten.substring(8);
        }
        return rewritten;
    }
}
