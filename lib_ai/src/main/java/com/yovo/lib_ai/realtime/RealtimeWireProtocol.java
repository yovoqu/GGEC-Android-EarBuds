package com.yovo.lib_ai.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ai.error.YoAiProtocolException;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 实时语音与 Live Sessions 的多态线协议策略接口。
 * 传输层（{@link RealtimeWebSocketLink}）不感知任何方言或帧格式，仅向当前策略委托
 * URL、握手头、建连首包、上下行帧编解码与优雅关闭帧。
 */
sealed interface RealtimeWireProtocol
        permits BaseRealtimeProtocol, OpenAiLiveProtocol, GeminiLiveProtocol {

    @NonNull
    static RealtimeWireProtocol forDialect(@NonNull YoRealtimeDialect dialect) {
        Objects.requireNonNull(dialect, "dialect");
        return switch (dialect) {
            case OPENAI_BETA -> new OpenAiRealtimeBetaProtocol();
            case OPENAI_GA -> new OpenAiRealtimeGaProtocol();
            case QWEN -> new QwenRealtimeProtocol();
            case OPENAI_LIVE -> OpenAiLiveProtocol.INSTANCE;
            case GEMINI_LIVE -> new GeminiLiveProtocol();
            case XAI_GROK -> new XaiGrokRealtimeProtocol();
        };
    }

    @NonNull
    String webSocketUrl(@NonNull YoRealtimeConfig config);

    @NonNull
    Map<String, String> handshakeHeaders(@NonNull YoRealtimeConfig config);

    @NonNull
    List<JSONObject> onTransportOpen(@NonNull YoRealtimeConfig config) throws JSONException;

    @NonNull
    InboundAction onTextFrame(@NonNull String text, @NonNull YoRealtimeConfig config)
            throws YoAiProtocolException, JSONException;

    @NonNull
    default InboundAction onBinaryFrame(@NonNull byte[] payload, @NonNull YoRealtimeConfig config)
            throws YoAiProtocolException {
        return InboundAction.Ignore.INSTANCE;
    }

    @Nullable
    default String encodeAudioFrame(@NonNull byte[] pcm16, @NonNull YoRealtimeConfig config) {
        return null;
    }

    @Nullable
    JSONObject encodeInput(@NonNull YoRealtimeInput input) throws JSONException;

    @Nullable
    default JSONObject encodeInput(
            @NonNull YoRealtimeInput input,
            @Nullable YoRealtimeConfig config) throws JSONException {
        return encodeInput(input);
    }

    @NonNull
    default List<JSONObject> encodeInputs(
            @NonNull YoRealtimeInput input,
            @Nullable YoRealtimeConfig config) throws JSONException {
        JSONObject frame = encodeInput(input, config);
        return frame == null ? List.of() : List.of(frame);
    }

    @Nullable
    JSONObject encodeGracefulClose() throws JSONException;

    /** 重置单会话协议状态（连接关闭或重建时调用）。 */
    default void reset() {
    }

    /** 服务端下行帧经协议解码后交给传输层执行的动作。 */
    sealed interface InboundAction {

        record Ignore() implements InboundAction {
            static final Ignore INSTANCE = new Ignore();
        }

        record Handshake(
                @NonNull List<JSONObject> replyFrames,
                boolean markReady,
                boolean emitOpened) implements InboundAction {
            public Handshake {
                replyFrames = List.copyOf(replyFrames);
            }
        }

        /** 文本增量来源通道，用于同一响应内防 audio_transcript 与 text 双流重复吐字。 */
        enum TextChannel {
            NONE,
            AUDIO_TRANSCRIPT,
            TEXT
        }

        record Emit(@NonNull YoRealtimeOutput output, @NonNull TextChannel textChannel)
                implements InboundAction {
            Emit(@NonNull YoRealtimeOutput output) {
                this(output, TextChannel.NONE);
            }

            public Emit {
                Objects.requireNonNull(output, "output");
                Objects.requireNonNull(textChannel, "textChannel");
            }
        }

        /** 单帧承载多个有序事件（例如 Gemini Live 单帧同时携带音视频块、转写与 turnComplete）。 */
        record EmitAll(@NonNull List<Emit> events) implements InboundAction {
            public EmitAll {
                events = List.copyOf(Objects.requireNonNull(events, "events"));
            }
        }

        record ServerClosed(@Nullable String reason, @Nullable YoRealtimeUsage usage)
                implements InboundAction {
        }
    }
}
