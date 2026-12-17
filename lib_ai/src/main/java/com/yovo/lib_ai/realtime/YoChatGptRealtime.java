package com.yovo.lib_ai.realtime;

import androidx.annotation.NonNull;

import com.yovo.lib_ai.models.YoModelInfo;
import com.yovo.lib_ai.models.YoModelRequirement;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * ChatGPT 实时语音能交给 APP 的能力，不是 APP 的选择。
 *
 * <p>这里只回答三件事：官方主机是哪一台、这条产品线能说哪几种方言、
 * 一份模型清单里哪些模型接得上实时会话。用哪台地址、选哪一个模型、用哪一种方言，
 * 由 APP 决定并展示。</p>
 */
public final class YoChatGptRealtime {

    /** 官方 OpenAI 主机。APP 可以改成兼容网关，不改时用这个。 */
    public static final String OFFICIAL_BASE_URL = "https://api.openai.com";

    /** OpenAI Live Sessions 稳定默认模型。 */
    public static final String DEFAULT_MODEL = "gpt-live-1.1";

    private static final List<YoRealtimeDialect> DIALECTS = List.of(
            YoRealtimeDialect.OPENAI_LIVE,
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
     * 顺序就是建议的展示顺序，第一项是默认（Live Sessions）。
     */
    @NonNull
    public static List<YoRealtimeDialect> dialects() {
        return DIALECTS;
    }

    @NonNull
    public static YoRealtimeDialect defaultDialect() {
        return YoRealtimeDialect.OPENAI_LIVE;
    }

    /**
     * 这份清单里接得上 ChatGPT 实时语音的模型。文本、向量、语音识别（含 whisper/transcribe）会被拿掉。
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
        return RealtimeClientSecretClient.create(config, ttlSeconds);
    }
}
