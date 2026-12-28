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

import java.util.LinkedHashMap;
import java.util.List;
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
        String url = pathOrUrl.startsWith("http://") || pathOrUrl.startsWith("https://")
                ? pathOrUrl
                : ProtocolSupport.url(target.baseUrl(), pathOrUrl);
        AiHttpRequest request = AiHttpRequest.builder(method, url)
                .headers(headers(target))
                .cancellation(token)
                .build();
        return port.execute(request);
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
