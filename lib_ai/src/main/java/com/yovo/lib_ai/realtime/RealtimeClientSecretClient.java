package com.yovo.lib_ai.realtime;

import androidx.annotation.NonNull;

import com.yovo.lib_ai.error.YoAiHttpException;
import com.yovo.lib_ai.error.YoAiProtocolException;
import com.yovo.lib_ai.models.YoServiceEndpoints;
import com.yovo.lib_ai.provider.lib_common.network.AiHttpRequest;
import com.yovo.lib_ai.provider.lib_common.network.AiHttpResponse;
import com.yovo.lib_ai.provider.lib_common.network.LibCommonNetworkProvider;

import org.json.JSONException;

import java.util.Objects;

/**
 * 包内临时密钥 HTTP 客户端，经统一 {@link LibCommonNetworkProvider#sharedRealtimePort()} 发送。
 */
final class RealtimeClientSecretClient {

    private static final long CLIENT_SECRET_TIMEOUT_MILLIS = 20_000L;

    private RealtimeClientSecretClient() {
    }

    @NonNull
    static YoRealtimeClientSecret create(@NonNull YoRealtimeConfig config, int ttlSeconds) {
        Objects.requireNonNull(config, "config");
        String payload;
        try {
            payload = OpenAiRealtimeGaProtocol.encodeClientSecretRequest(config, ttlSeconds).toString();
        } catch (JSONException exception) {
            throw new YoAiProtocolException("client_secrets 请求编码失败", null, exception);
        }
        String url = YoServiceEndpoints.realtimeClientSecrets(config.baseUrl());
        AiHttpResponse response = LibCommonNetworkProvider.sharedRealtimePort().execute(
                AiHttpRequest.builder("POST", url)
                        .header("Authorization", "Bearer " + config.apiKey())
                        .jsonBody(payload)
                        .timeoutMillis(CLIENT_SECRET_TIMEOUT_MILLIS)
                        .build());
        String bodyText = response.bodyString();
        if (!response.isSuccessful()) {
            long retryAfterMs = response.retryAfterMillis() != null
                    ? response.retryAfterMillis()
                    : YoAiHttpException.parseRetryAfterMs(response.header("Retry-After"));
            throw new YoAiHttpException(
                    "签发 client_secret 失败（HTTP " + response.statusCode() + "）",
                    response.statusCode(), response.requestId(), null, bodyText, retryAfterMs);
        }
        return OpenAiRealtimeGaProtocol.parseClientSecret(bodyText);
    }
}
