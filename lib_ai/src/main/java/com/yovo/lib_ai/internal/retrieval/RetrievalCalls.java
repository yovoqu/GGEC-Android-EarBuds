package com.yovo.lib_ai.internal.retrieval;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ai.internal.protocol.ProtocolSupport;
import com.yovo.lib_ai.internal.runtime.CancelToken;
import com.yovo.lib_ai.platform.YoServiceTarget;
import com.yovo.lib_ai.provider.lib_common.network.AiHttpRequest;
import com.yovo.lib_ai.provider.lib_common.network.AiHttpResponse;
import com.yovo.lib_ai.provider.lib_common.network.AiMultipartPart;
import com.yovo.lib_ai.provider.lib_common.network.AiNetworkPort;

import org.json.JSONObject;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 检索类服务共用的请求装配。 */
public final class RetrievalCalls {

    private RetrievalCalls() {
    }

    @NonNull
    public static Map<String, String> headers(@NonNull YoServiceTarget target) {
        Map<String, String> headers = new LinkedHashMap<>(target.headers());
        headers.put("Accept", "application/json");
        headers.put("User-Agent", "lib_ai");
        return headers;
    }

    @NonNull
    public static AiHttpResponse json(
            @NonNull AiNetworkPort port,
            @NonNull YoServiceTarget target,
            @NonNull String method,
            @NonNull String path,
            @Nullable JSONObject body,
            @NonNull CancelToken token) {
        AiHttpRequest request = AiHttpRequest.builder(method, ProtocolSupport.url(target.baseUrl(), path))
                .headers(headers(target))
                .jsonBody(body == null ? null : body.toString())
                .cancellation(token)
                .build();
        return port.execute(request);
    }

    @NonNull
    public static AiHttpResponse raw(
            @NonNull AiNetworkPort port,
            @NonNull YoServiceTarget target,
            @NonNull String method,
            @NonNull String pathOrUrl,
            @NonNull CancelToken token) {
        boolean absolute = pathOrUrl.startsWith("http://") || pathOrUrl.startsWith("https://");
        String url = absolute ? pathOrUrl : ProtocolSupport.url(target.baseUrl(), pathOrUrl);
        Map<String, String> requestHeaders = headers(target);
        if (absolute && !isSameOrigin(target.baseUrl(), url)) {
            requestHeaders.entrySet().removeIf(entry -> isAuthHeader(entry.getKey()));
        }
        AiHttpRequest request = AiHttpRequest.builder(method, url)
                .headers(requestHeaders)
                .cancellation(token)
                .build();
        return port.execute(request);
    }

    static boolean isSameOrigin(@Nullable String baseUrl, @Nullable String targetUrl) {
        if (baseUrl == null || targetUrl == null) {
            return false;
        }
        try {
            URI base = URI.create(baseUrl.trim());
            URI target = URI.create(targetUrl.trim());
            String baseScheme = base.getScheme();
            String targetScheme = target.getScheme();
            String baseHost = base.getHost();
            String targetHost = target.getHost();
            if (baseScheme == null || targetScheme == null || baseHost == null || targetHost == null) {
                return false;
            }
            return baseScheme.equalsIgnoreCase(targetScheme)
                    && baseHost.equalsIgnoreCase(targetHost)
                    && effectivePort(base) == effectivePort(target);
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    private static int effectivePort(@NonNull URI uri) {
        int port = uri.getPort();
        if (port >= 0) {
            return port;
        }
        String scheme = uri.getScheme();
        if ("https".equalsIgnoreCase(scheme)) {
            return 443;
        }
        if ("http".equalsIgnoreCase(scheme)) {
            return 80;
        }
        return -1;
    }

    private static boolean isAuthHeader(@Nullable String name) {
        if (name == null) {
            return false;
        }
        String lowered = name.trim().toLowerCase(Locale.ROOT);
        return "authorization".equals(lowered)
                || "x-api-key".equals(lowered)
                || "x-goog-api-key".equals(lowered)
                || "api-key".equals(lowered);
    }

    @NonNull
    public static AiHttpResponse multipart(
            @NonNull AiNetworkPort port,
            @NonNull YoServiceTarget target,
            @NonNull String path,
            @NonNull List<AiMultipartPart> parts,
            @NonNull CancelToken token) {
        AiHttpRequest request = AiHttpRequest.builder("POST", ProtocolSupport.url(target.baseUrl(), path))
                .headers(headers(target))
                .multipartParts(parts)
                .cancellation(token)
                .build();
        return port.execute(request);
    }
}
