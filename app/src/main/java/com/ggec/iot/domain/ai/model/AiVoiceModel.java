package com.ggec.iot.domain.ai.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Optional;

/**
 * 语音交流模式可选的模型。
 *
 * <p><b>为什么不复用文本平台里的模型</b>：文本模型是用户从平台拉回来的一串 id，
 * 语音模型则是"一条实时连接 + 固定端点 + 固定协议"的组合。把两者塞进同一个列表，
 * 用户会看到一堆连不上的对话模型，选中之后要到拨号时才失败。所以语音模型由 APP
 * 在代码里预设成一张表：换模型只是换一项预设，不依赖用户先配好哪个文本平台。</p>
 *
 * <p>这张表是语音模式的唯一真相：端点与模型 id 都只写在这里，界面只认
 * {@link #displayName()}，不自己拼地址。新增一家只需要加一个枚举值。</p>
 */
public enum AiVoiceModel {

    /** OpenAI Realtime GA 默认模型（支持实时音视频多模态与工具调用；gpt-live* 为纯音频全双工特化模型）。 */
    CHATGPT("chatgpt", "ChatGPT", "https://api.openai.com",
            "gpt-realtime"),

    /** 阿里云百炼的 Qwen Omni 实时模型，走通义 Realtime 方言（/api-ws/v1/realtime），支持音视频多模态与工具调用。 */
    QWEN("qwen", "Qwen", "https://dashscope.aliyuncs.com",
            "qwen3.8-omni-flash-realtime");

    private final String id;
    private final String displayName;
    private final String baseUrl;
    private final String realtimeModel;

    AiVoiceModel(String id, String displayName, String baseUrl, String realtimeModel) {
        this.id = id;
        this.displayName = displayName;
        this.baseUrl = baseUrl;
        this.realtimeModel = realtimeModel;
    }

    /** 存进设置文档的稳定标识；改显示名不会让用户的选择失效。 */
    @NonNull
    public String id() {
        return id;
    }

    @NonNull
    public String displayName() {
        return displayName;
    }

    /** 实时链路的主机基址；具体路径（{@code /v1/live/sessions} / {@code /v1/realtime}）由传输层按模型方言追加。 */
    @NonNull
    public String baseUrl() {
        return baseUrl;
    }

    /** 实时模型 id：它是端点地址的一部分，连上之后不能再换。 */
    @NonNull
    public String realtimeModel() {
        return realtimeModel;
    }

    /** 新装应用的起点：ChatGPT 的实时接口最通用。这是产品默认值的单点定义，不是解析兜底。 */
    @NonNull
    public static AiVoiceModel defaultModel() {
        return CHATGPT;
    }

    /** 持久化值是 {@link #id()}；解析不出来就是空的，由解码方按文档损坏处理。 */
    public static Optional<AiVoiceModel> fromId(@Nullable String id) {
        if (id == null) {
            return Optional.empty();
        }
        for (AiVoiceModel model : values()) {
            if (model.id.equals(id)) {
                return Optional.of(model);
            }
        }
        return Optional.empty();
    }
}
