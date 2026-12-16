package com.yovo.lib_ai.realtime;

import androidx.annotation.NonNull;

import com.yovo.lib_ai.error.YoAiHttpException;
import com.yovo.lib_ai.error.YoAiProtocolException;
import com.yovo.lib_ai.error.YoAiTransportException;
import com.yovo.lib_ai.models.YoModelInfo;
import com.yovo.lib_ai.models.YoModelRequirement;
import com.yovo.lib_ai.models.YoServiceEndpoints;

import org.json.JSONException;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

import okhttp3.MediaType;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;

/**
 * ChatGPT Realtime 能交给 APP 的能力，不是 APP 的选择。
 *
 * <p>这里只回答三件事：官方主机是哪一台、这条产品线能说哪几种方言、
 * 一份模型清单里哪些模型接得上实时会话。用哪台地址、选哪一个模型、用哪一种方言，
 * 由 APP 决定并展示。</p>
 */
public final class YoChatGptRealtime {

    /** 官方 OpenAI 主机。APP 可以改成兼容网关，不改时用这个。 */
    public static final String OFFICIAL_BASE_URL = "https://api.openai.com";

    /** OpenAI Realtime GA 稳定默认模型别名。 */
    public static final String DEFAULT_MODEL = "gpt-realtime";

    private static final MediaType JSON_MEDIA_TYPE = MediaType.get("application/json; charset=utf-8");

    private static final List<YoRealtimeDialect> DIALECTS = List.of(
            YoRealtimeDialect.OPENAI_GA,
            YoRealtimeDialect.OPENAI_BETA);

    private YoChatGptRealtime() {
    }

    @NonNull
    public static String officialBaseUrl() {
        return OFFICIAL_BASE_URL;
    }

    @NonNull
    public static String defaultModel() {
        return DEFAULT_MODEL;
    }

    /**
     * ChatGPT 这条线能说的方言。通义不在里面：那是另一家产品的线路。
     * 顺序就是建议的展示顺序，第一项是默认（GA）。
     */
    @NonNull
    public static List<YoRealtimeDialect> dialects() {
        return DIALECTS;
    }

    @NonNull
    public static YoRealtimeDialect defaultDialect() {
        return YoRealtimeDialect.OPENAI_GA;
    }

    /**
     * 这份清单里接得上 ChatGPT Realtime 的模型。文本、向量、图片会被拿掉。
     * 名字里带 {@code realtime}、平台没另报类别时，按推断也算能接——否则官方
     * {@code /v1/models} 只给 id 的实时模型会从列表里消失。
     */
    @NonNull
    public static List<YoModelInfo> offered(@NonNull List<YoModelInfo> models) {
        YoModelRequirement requirement = YoModelRequirement.realtime();
        List<YoModelInfo> offered = new ArrayList<>();
        for (YoModelInfo model : models) {
            if (model != null && requirement.fit(model.spec()).accepted()) {
                offered.add(model);
            }
        }
        return List.copyOf(offered);
    }

    /**
     * 调用 OpenAI Realtime GA 专属端点 {@code POST /v1/realtime/client_secrets} 签发短时效临时密钥（{@code ek_...}）。
     * 阻塞操作，请在后台线程调用；仅适用于 {@link YoRealtimeDialect#OPENAI_GA}。
     *
     * @param config     GA 会话配置（使用其中的 {@code baseUrl}、{@code apiKey} 与 GA 会话参数）
     * @param ttlSeconds 临时密钥有效秒数（例如 600）
     */
    @NonNull
    public static YoRealtimeClientSecret createClientSecret(
            @NonNull YoRealtimeConfig config,
            int ttlSeconds) {
        Objects.requireNonNull(config, "config");
        String payload;
        try {
            payload = RealtimeProtocol.encodeClientSecretRequest(config, ttlSeconds).toString();
        } catch (JSONException exception) {
            throw new YoAiProtocolException("client_secrets 请求编码失败", null, exception);
        }
        String url = YoServiceEndpoints.realtimeClientSecrets(config.baseUrl());
        Request request = new Request.Builder()
                .url(url)
                .header(RealtimeProtocol.HEADER_AUTHORIZATION, "Bearer " + config.apiKey())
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
            return RealtimeProtocol.parseClientSecret(bodyText);
        } catch (IOException exception) {
            throw new YoAiTransportException("签发 client_secret 网络异常", exception);
        }
    }
}
