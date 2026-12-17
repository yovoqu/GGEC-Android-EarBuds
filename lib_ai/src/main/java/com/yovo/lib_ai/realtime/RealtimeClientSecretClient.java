package com.yovo.lib_ai.realtime;

import androidx.annotation.NonNull;

import com.yovo.lib_ai.error.YoAiHttpException;
import com.yovo.lib_ai.error.YoAiProtocolException;
import com.yovo.lib_ai.error.YoAiTransportException;
import com.yovo.lib_ai.models.YoServiceEndpoints;

import org.json.JSONException;

import java.io.IOException;
import java.util.Objects;

import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * 包内临时密钥 HTTP 客户端，隔离 OkHttp 细节以保证公开 API 类 {@link YoChatGptRealtime}
 * 不直接依赖 {@code okhttp3.*}。
 */
final class RealtimeClientSecretClient {

    private static final MediaType JSON_MEDIA_TYPE =
            MediaType.get("application/json; charset=utf-8");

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
        Request request = new Request.Builder()
                .url(url)
                .header(RealtimeWireCodec.HEADER_AUTHORIZATION, "Bearer " + config.apiKey())
                .post(RequestBody.create(payload, JSON_MEDIA_TYPE))
                .build();
        try (Response response = RealtimeWebSocketLink.SHARED_CLIENT.newCall(request).execute()) {
            ResponseBody body = response.body();
            String bodyText = body == null ? "" : body.string();
            if (!response.isSuccessful()) {
                throw new YoAiHttpException(
                        "签发 client_secret 失败（HTTP " + response.code() + "）",
                        response.code(), null, null, bodyText);
            }
            return OpenAiRealtimeGaProtocol.parseClientSecret(bodyText);
        } catch (IOException exception) {
            throw new YoAiTransportException("签发 client_secret 网络异常", exception);
        }
    }
}
