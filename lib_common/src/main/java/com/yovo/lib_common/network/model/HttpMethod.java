package com.yovo.lib_common.network.model;

/**
 * HTTP 请求方法枚举。
 */
public enum HttpMethod {
    GET(false),
    POST(true),
    PUT(true),
    PATCH(true),
    DELETE(false),
    HEAD(false),
    OPTIONS(false);

    private final boolean requiresBody;

    HttpMethod(boolean requiresBody) {
        this.requiresBody = requiresBody;
    }

    /** OkHttp 要求 POST / PUT / PATCH 必须携带请求体（可为空体）。 */
    public boolean requiresBody() {
        return requiresBody;
    }

    public static HttpMethod fromName(String name) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("HTTP method must not be blank");
        }
        return HttpMethod.valueOf(name.trim().toUpperCase(java.util.Locale.ROOT));
    }
}
