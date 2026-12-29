package com.yovo.lib_ai.realtime;

import androidx.annotation.NonNull;

import com.yovo.lib_ai.models.YoModelInference;
import com.yovo.lib_ai.models.YoModelInfo;
import com.yovo.lib_ai.models.YoModelRequirement;
import com.yovo.lib_ai.models.spec.YoModelCategory;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * ChatGPT 语音双线能力边界（严格隔离 Realtime 轮次协议与 Live 全双工协议）：
 * <ul>
 *   <li><b>Realtime 线（{@link YoModelCategory#REALTIME}）</b>：走 {@code /v1/realtime}（GA / Beta），
 *       适用 {@code gpt-realtime} / {@code gpt-realtime-1.5} / {@code gpt-realtime-2.1} / {@code gpt-realtime-mini}，
 *       支持原生工具调用、视觉图片输入、显式轮次/VAD 控制与动态 {@code session.update}；</li>
 *   <li><b>Live 线（{@link YoModelCategory#LIVE}）</b>：走 {@code /v1/live/sessions}（{@link YoRealtimeDialect#OPENAI_LIVE}），
 *       适用 {@code gpt-live-1} / {@code gpt-live-1.1} / {@code gpt-live-1.2}，
 *       原生连续全双工 + 客户端/Responses 委派（{@code delegation}）+ {@code session.instructions/commentary/thinking.append}。</li>
 * </ul>
 */
public final class YoChatGptRealtime {

    /** 官方 OpenAI 主机。APP 可以改成兼容网关，不改时用这个。 */
    public static final String OFFICIAL_BASE_URL = "https://api.openai.com";

    /** 默认全能力实时模型（OpenAI Realtime GA：完整支持双向音频、视觉上下文、工具调用与语义断句）。 */
    public static final String DEFAULT_MODEL = "gpt-realtime";

    /** OpenAI Realtime GA 推荐模型（支持完整工具调用、图片上下文、语义断句与动态 session.update）。 */
    public static final String DEFAULT_GA_MODEL = "gpt-realtime";

    /** OpenAI Live Sessions 原生全双工推荐模型（走 {@code /v1/live/sessions}，支持客户端委派与实时解说注入）。 */
    public static final String DEFAULT_LIVE_MODEL = "gpt-live-1.1";

    /** OpenAI Realtime / Live 官方音色清单（按推荐顺序）。 */
    private static final List<String> OFFICIAL_VOICES = List.of(
            "marin", "cedar", "alloy", "ash", "ballad", "coral", "echo", "sage", "shimmer", "verse");

    private static final List<YoRealtimeDialect> DIALECTS = List.of(
            YoRealtimeDialect.OPENAI_GA,
            YoRealtimeDialect.OPENAI_LIVE,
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

    @NonNull
    public static String defaultGaModel() {
        return DEFAULT_GA_MODEL;
    }

    @NonNull
    public static String defaultLiveModel() {
        return DEFAULT_LIVE_MODEL;
    }

    /** ChatGPT 实时/Live 语音官方可选音色列表，首项为默认推荐音色。 */
    @NonNull
    public static List<String> voices() {
        return OFFICIAL_VOICES;
    }

    /** 判断模型 ID 是否归属 OpenAI Live Sessions（{@code /v1/live/sessions}）。 */
    public static boolean isLiveModel(@NonNull String modelId) {
        return YoModelInference.isLiveVoiceModel(modelId);
    }

    /** 判断模型 ID 是否归属 OpenAI Realtime（{@code /v1/realtime} GA 或 Beta）。 */
    public static boolean isRealtimeModel(@NonNull String modelId) {
        return !isLiveModel(modelId)
                && YoModelInference.categoryOf(modelId) == YoModelCategory.REALTIME;
    }

    /**
     * 按会话能力需求解析实际应连接的模型：
     * 当调用方明确要求「实时轮次内原生 Function Calling」且所选模型属于 {@link YoRealtimeDialect#OPENAI_LIVE} 时，
     * 路由到 {@link #DEFAULT_GA_MODEL}；若希望以 Live 客户端委派模式原生直连 {@code gpt-live-*}，
     * 请直接保留原模型或传入 {@code requiresNativeInLoopTools = false}。
     */
    @NonNull
    public static String resolveModelForCapabilities(
            @NonNull String baseUrl,
            @NonNull String model,
            boolean requiresNativeInLoopTools) {
        Objects.requireNonNull(baseUrl, "baseUrl");
        Objects.requireNonNull(model, "model");
        if (requiresNativeInLoopTools) {
            YoRealtimeDialect dialect = YoRealtimeDialect.infer(baseUrl, model);
            if (dialect == YoRealtimeDialect.OPENAI_LIVE && !dialect.supportsTools()) {
                return DEFAULT_GA_MODEL;
            }
            if (dialect == YoRealtimeDialect.GEMINI_LIVE) {
                return model;
            }
        }
        return model;
    }

    /**
     * ChatGPT 这条线能说的方言。通义不在里面：那是另一家产品的线路。
     * 顺序就是建议的展示顺序，第一项是默认（OpenAI Realtime GA，全能力）。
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
     * 返回全部可接入 ChatGPT 语音对话的模型（含 {@link YoModelCategory#REALTIME} 与 {@link YoModelCategory#LIVE}）。
     */
    @NonNull
    public static List<YoModelInfo> offered(@NonNull List<YoModelInfo> models) {
        YoModelRequirement realtimeReq = YoModelRequirement.realtime();
        YoModelRequirement liveReq = YoModelRequirement.live();
        List<YoModelInfo> offered = new ArrayList<>();
        for (YoModelInfo model : models) {
            if (model != null
                    && (realtimeReq.fit(model.spec()).accepted() || liveReq.fit(model.spec()).accepted())) {
                offered.add(model);
            }
        }
        return List.copyOf(offered);
    }

    /** 仅筛选 OpenAI Realtime 轮次协议模型（{@code gpt-realtime*} / {@code gpt-4o-realtime*}）。 */
    @NonNull
    public static List<YoModelInfo> offeredRealtime(@NonNull List<YoModelInfo> models) {
        YoModelRequirement realtimeReq = YoModelRequirement.realtime();
        List<YoModelInfo> offered = new ArrayList<>();
        for (YoModelInfo model : models) {
            if (model != null && realtimeReq.fit(model.spec()).accepted()) {
                offered.add(model);
            }
        }
        return List.copyOf(offered);
    }

    /** 仅筛选 OpenAI Live 原生全双工协议模型（{@code gpt-live-1*}）。 */
    @NonNull
    public static List<YoModelInfo> offeredLive(@NonNull List<YoModelInfo> models) {
        YoModelRequirement liveReq = YoModelRequirement.live();
        List<YoModelInfo> offered = new ArrayList<>();
        for (YoModelInfo model : models) {
            if (model != null && liveReq.fit(model.spec()).accepted()) {
                offered.add(model);
            }
        }
        return List.copyOf(offered);
    }

    /**
     * 调用 OpenAI Realtime GA 专属端点 {@code POST /v1/realtime/client_secrets} 签发短时效临时密钥（{@code ek_...}）。
     * 阻塞操作，请在后台线程调用；仅适用于 {@link YoRealtimeDialect#OPENAI_GA}。
     */
    @NonNull
    public static YoRealtimeClientSecret createClientSecret(
            @NonNull YoRealtimeConfig config,
            int ttlSeconds) {
        Objects.requireNonNull(config, "config");
        return RealtimeClientSecretClient.create(config, ttlSeconds);
    }
}
