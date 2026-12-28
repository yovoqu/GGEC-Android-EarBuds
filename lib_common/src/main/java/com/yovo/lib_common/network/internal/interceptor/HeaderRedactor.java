package com.yovo.lib_common.network.internal.interceptor;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Collection;
import java.util.Set;
import java.util.TreeSet;

/**
 * 敏感请求/响应头脱敏工具（参考 OkHttp HttpLoggingInterceptor）。
 * 支持默认脱敏集 + 自定义业务脱敏头。
 */
public final class HeaderRedactor {

    private static final String REDACTED = "██";
    private static final Set<String> DEFAULT_SENSITIVE = Set.of(
            "Authorization",
            "Proxy-Authorization",
            "Cookie",
            "Set-Cookie",
            "X-Api-Key",
            "Api-Key",
            "X-Auth-Token");

    private final Set<String> sensitiveNames;

    public HeaderRedactor(@Nullable Collection<String> additionalNames) {
        TreeSet<String> merged = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        merged.addAll(DEFAULT_SENSITIVE);
        if (additionalNames != null) {
            for (String name : additionalNames) {
                if (name != null && !name.isBlank()) {
                    merged.add(name);
                }
            }
        }
        this.sensitiveNames = merged;
    }

    public boolean isSensitive(@NonNull String name) {
        return sensitiveNames.contains(name);
    }

    @NonNull
    public String redact(@NonNull String name, @NonNull String value) {
        return isSensitive(name) ? REDACTED : value;
    }
}
