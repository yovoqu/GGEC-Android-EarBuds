package com.ggec.iot.domain.ai.port;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.model.AiFailure;

import java.util.Objects;

/**
 * 实时链路交还的数据。页面不直接收它，会话把它收成快照。
 */
public sealed interface AiRealtimeOutput {

    /**
     * 会话握手建立完成，并携带协商确定后的上下行线速率。
     *
     * @param inputSampleRateHz  上行音频协议要求的采样率（Hz）
     * @param outputSampleRateHz 下行音频协议输出的采样率（Hz）
     * @param nativeFullDuplex   是否由模型原生接管连续全双工对话流
     */
    record Opened(int inputSampleRateHz, int outputSampleRateHz, boolean nativeFullDuplex)
            implements AiRealtimeOutput {
        public Opened(int inputSampleRateHz, int outputSampleRateHz) {
            this(inputSampleRateHz, outputSampleRateHz, false);
        }

        public Opened {
            if (inputSampleRateHz <= 0 || outputSampleRateHz <= 0) {
                throw new IllegalArgumentException("sampleRateHz must be positive");
            }
        }
    }

    /** 服务端开始生成一轮新响应，用于多轮与打断场景的响应隔离。 */
    record ResponseCreated(@Nullable String responseId) implements AiRealtimeOutput {
    }

    /** 服务端已提交一段用户音频缓冲，携带 itemId 供字幕有序占位。 */
    record InputCommitted(@Nullable String itemId) implements AiRealtimeOutput {
    }

    /** 助手文字增量。 */
    record AssistantText(@NonNull String delta, @Nullable String responseId)
            implements AiRealtimeOutput {
        public AssistantText(@NonNull String delta) {
            this(delta, null);
        }

        public AssistantText {
            Objects.requireNonNull(delta, "delta");
        }
    }

    /**
     * 助手的一段 PCM16。
     *
     * @param sampleRateHz 播放这段字节要用的速率
     * @param itemId       服务端给这一条回答的 id；打断时用它定位要截断的条目。老网关可能为空。
     * @param contentIndex 同一 item 内的音频序号
     * @param responseId   所属响应 id，用于过滤已打断响应的在途残余音频
     */
    record AssistantAudio(@NonNull byte[] pcm16, int sampleRateHz,
                          @Nullable String itemId, int contentIndex,
                          @Nullable String responseId) implements AiRealtimeOutput {
        public AssistantAudio(@NonNull byte[] pcm16, int sampleRateHz,
                              @Nullable String itemId, int contentIndex) {
            this(pcm16, sampleRateHz, itemId, contentIndex, null);
        }

        public AssistantAudio {
            Objects.requireNonNull(pcm16, "pcm16");
            if (sampleRateHz <= 0) {
                throw new IllegalArgumentException("sampleRateHz must be positive");
            }
        }
    }

    record UserSpeechStarted() implements AiRealtimeOutput {
    }

    record UserSpeechStopped() implements AiRealtimeOutput {
    }

    /** 用户发言转写文本（整句定稿）。 */
    record UserTranscript(@NonNull String transcript, @Nullable String itemId)
            implements AiRealtimeOutput {
        public UserTranscript {
            Objects.requireNonNull(transcript, "transcript");
        }
    }

    /** 用户发言转写流式增量。 */
    record UserTranscriptDelta(@NonNull String delta, @Nullable String itemId)
            implements AiRealtimeOutput {
        public UserTranscriptDelta {
            Objects.requireNonNull(delta, "delta");
        }
    }

    record ResponseDone(@Nullable String responseId) implements AiRealtimeOutput {
        public ResponseDone() {
            this(null);
        }
    }

    /** 模型请求执行一个 Function Calling 工具。 */
    record ToolCall(@NonNull String callId, @NonNull String name, @NonNull String arguments)
            implements AiRealtimeOutput {
        public ToolCall {
            Objects.requireNonNull(callId, "callId");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(arguments, "arguments");
        }
    }

    record Failed(@NonNull AiFailure failure) implements AiRealtimeOutput {
        public Failed {
            Objects.requireNonNull(failure, "failure");
        }
    }
}
