package com.yovo.lib_common.network.model;

import androidx.annotation.NonNull;

import java.util.Objects;

/**
 * 不可变 HTTP Cookie 模型（不暴露 okhttp3.Cookie）。
 */
public final class NetworkCookie {

    private final String name;
    private final String value;
    private final long expiresAtMillis;
    private final String domain;
    private final String path;
    private final boolean secure;
    private final boolean httpOnly;
    private final boolean persistent;
    private final boolean hostOnly;

    public NetworkCookie(
            @NonNull String name,
            @NonNull String value,
            long expiresAtMillis,
            @NonNull String domain,
            @NonNull String path,
            boolean secure,
            boolean httpOnly,
            boolean persistent,
            boolean hostOnly) {
        this.name = Objects.requireNonNull(name, "name");
        this.value = Objects.requireNonNull(value, "value");
        this.expiresAtMillis = expiresAtMillis;
        this.domain = Objects.requireNonNull(domain, "domain");
        this.path = Objects.requireNonNull(path, "path");
        this.secure = secure;
        this.httpOnly = httpOnly;
        this.persistent = persistent;
        this.hostOnly = hostOnly;
    }

    @NonNull
    public String name() {
        return name;
    }

    @NonNull
    public String value() {
        return value;
    }

    public long expiresAtMillis() {
        return expiresAtMillis;
    }

    @NonNull
    public String domain() {
        return domain;
    }

    @NonNull
    public String path() {
        return path;
    }

    public boolean secure() {
        return secure;
    }

    public boolean httpOnly() {
        return httpOnly;
    }

    public boolean persistent() {
        return persistent;
    }

    public boolean hostOnly() {
        return hostOnly;
    }

    public boolean isExpired(long nowMillis) {
        return expiresAtMillis < nowMillis;
    }

    /** 唯一标识键（参考 PersistentCookieJar 的 IdentifiableCookie）。 */
    @NonNull
    public String identityKey() {
        return name + "|" + domain + "|" + path + "|" + (secure ? '1' : '0') + "|" + (hostOnly ? '1' : '0');
    }

    public boolean matches(@NonNull String url) {
        java.net.URI uri;
        try {
            uri = java.net.URI.create(url);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (scheme == null || host == null) {
            return false;
        }
        if (secure && !"https".equalsIgnoreCase(scheme) && !"wss".equalsIgnoreCase(scheme)) {
            return false;
        }
        String lowerHost = host.toLowerCase(java.util.Locale.ROOT);
        String lowerDomain = domain.toLowerCase(java.util.Locale.ROOT);
        boolean domainMatch = hostOnly
                ? lowerHost.equals(lowerDomain)
                : lowerHost.equals(lowerDomain)
                || (lowerHost.endsWith("." + lowerDomain) && !isIpAddress(lowerHost));
        if (!domainMatch) {
            return false;
        }
        String requestPath = uri.getPath();
        if (requestPath == null || requestPath.isEmpty()) {
            requestPath = "/";
        }
        if (requestPath.equals(path)) {
            return true;
        }
        if (requestPath.startsWith(path)) {
            return path.endsWith("/") || requestPath.charAt(path.length()) == '/';
        }
        return false;
    }

    private static boolean isIpAddress(String host) {
        if (host.contains(":")) {
            return true;
        }
        for (int i = 0; i < host.length(); i++) {
            char c = host.charAt(i);
            if (!Character.isDigit(c) && c != '.') {
                return false;
            }
        }
        return !host.isEmpty();
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof NetworkCookie other)) {
            return false;
        }
        return identityKey().equals(other.identityKey());
    }

    @Override
    public int hashCode() {
        return identityKey().hashCode();
    }
}
