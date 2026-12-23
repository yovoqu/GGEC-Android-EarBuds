package com.ggec.iot.domain.ai.port;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.model.AiToolSpec;

import java.util.List;

/**
 * 实时语音链路。一条长连接同时承担上行音频、控制命令、下行音频与文本增量。
 *
 * <p>上行与下行协商后的线速率通过 {@link AiRealtimeOutput.Opened} 向上游公布；
 * 音频块、打断、截断与清空统一走 {@link #send(AiRealtimeInput)} 单入口。</p>
 */
public interface AiRealtimeLink {

    /** 建立连接。结果走 {@link Listener#onOutput}。 */
    void open(@NonNull Config config, @NonNull Listener listener);

    /** 送一段音频，或发送取消/截断/清空控制指令。 */
    void send(@NonNull AiRealtimeInput input);

    /** 关闭连接并释放。幂等。 */
    void close();

    /**
     * 连接参数表达目标平台端点、密钥、模型、是否允许服务端插话打断、系统提示词、工具清单、
     * 可选音色与语义断句偏好；方言细节留在基础设施适配器内部解析。
     */
    record Config(@NonNull String baseUrl, @NonNull String apiKey, @NonNull String model,
                  boolean allowBargeIn, @Nullable String instructions,
                  @NonNull List<AiToolSpec> tools,
                  @Nullable String voice,
                  boolean semanticVad) {
        public Config {
            tools = tools == null ? List.of() : List.copyOf(tools);
        }

        public Config(@NonNull String baseUrl, @NonNull String apiKey, @NonNull String model,
                      boolean allowBargeIn, @Nullable String instructions,
                      @NonNull List<AiToolSpec> tools) {
            this(baseUrl, apiKey, model, allowBargeIn, instructions, tools, null, true);
        }

        public Config(@NonNull String baseUrl, @NonNull String apiKey, @NonNull String model,
                      boolean allowBargeIn, @Nullable String instructions) {
            this(baseUrl, apiKey, model, allowBargeIn, instructions, List.of(), null, true);
        }

        public Config(@NonNull String baseUrl, @NonNull String apiKey, @NonNull String model,
                      boolean allowBargeIn) {
            this(baseUrl, apiKey, model, allowBargeIn, null, List.of(), null, true);
        }

        public Config(@NonNull String baseUrl, @NonNull String apiKey, @NonNull String model) {
            this(baseUrl, apiKey, model, true, null, List.of(), null, true);
        }
    }

    interface Listener {
        void onOutput(@NonNull AiRealtimeOutput output);
    }
}
