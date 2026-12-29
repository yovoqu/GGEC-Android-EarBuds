package com.yovo.lib_ai.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ai.error.YoAiErrorKind;

import java.util.Objects;

/**
 * 一条实时会话交还给调用方的数据。每种输出只承载自己的强类型字段，不再经中间通用事件包装。
 *
 * <p>配置确认（{@code session.updated}）作为内部流控闸门留在库内。</p>
 */
public sealed interface YoRealtimeOutput {

    /**
     * 服务端会话已建立，可以开始按线上声明速率送音频与接收下行音频。
     *
     * @param inputSampleRateHz  会话上行线格式采样率
     * @param outputSampleRateHz 会话下行线格式采样率
     * @param nativeFullDuplex   是否由模型原生接管连续全双工对话流
     */
    record Opened(int inputSampleRateHz, int outputSampleRateHz, boolean nativeFullDuplex)
            implements YoRealtimeOutput {
        public Opened(int inputSampleRateHz, int outputSampleRateHz) {
            this(inputSampleRateHz, outputSampleRateHz, false);
        }

        public Opened {
            if (inputSampleRateHz <= 0 || outputSampleRateHz <= 0) {
                throw new IllegalArgumentException("Wire sample rates must be positive");
            }
        }
    }

    /** 服务端 VAD 判定用户开口。 */
    record SpeechStarted() implements YoRealtimeOutput {
    }

    /** 服务端 VAD 判定用户说完一句。 */
    record SpeechStopped() implements YoRealtimeOutput {
    }

    /** 服务端开始生成一轮新响应（{@code response.created}），用于多轮与打断场景的响应隔离。 */
    record ResponseCreated(@Nullable String responseId) implements YoRealtimeOutput {
    }

    /** 服务端已提交一段用户语音缓冲（{@code input_audio_buffer.committed}），用于按 {@code itemId} 预占用户字幕槽位。 */
    record InputCommitted(@Nullable String itemId) implements YoRealtimeOutput {
    }

    /** 助手文字增量（非全句）。 */
    record AssistantText(@NonNull String delta, @Nullable String responseId) implements YoRealtimeOutput {
        public AssistantText(@NonNull String delta) {
            this(delta, null);
        }

        public AssistantText {
            Objects.requireNonNull(delta, "delta");
        }
    }

    /** 助手单句口语转写定稿（用于全双工 Live 通道，独立于底层音频播报生命周期，避免提前冲掉尾音）。 */
    record AssistantTranscriptDone(@NonNull String transcript, @Nullable String responseId)
            implements YoRealtimeOutput {
        public AssistantTranscriptDone {
            Objects.requireNonNull(transcript, "transcript");
        }
    }

    /** 全双工流式会话的周期性用量遥测（如 {@code session.usage.updated}，不代表当前音频播报回合结束）。 */
    record UsageUpdated(@NonNull YoRealtimeUsage usage) implements YoRealtimeOutput {
        public UsageUpdated {
            Objects.requireNonNull(usage, "usage");
        }
    }

    /**
     * 助手的一段音频载荷，字节速率与 {@link Opened#outputSampleRateHz()} 一致。
     *
     * @param itemId 服务端给这一条回答的 id，打断时用以定位截断条目；部分兼容网关可能为空
     * @param contentIndex 同一 item 内的音频内容序号
     * @param responseId 所属响应的 id，用于过滤已取消响应的在途残余帧
     */
    record AssistantAudio(@NonNull byte[] pcm16, @Nullable String itemId, int contentIndex,
                          @Nullable String responseId)
            implements YoRealtimeOutput {
        public AssistantAudio(@NonNull byte[] pcm16, @Nullable String itemId, int contentIndex) {
            this(pcm16, itemId, contentIndex, null);
        }

        public AssistantAudio {
            Objects.requireNonNull(pcm16, "pcm16");
        }
    }

    /** 用户发言转写结果（整句定稿）。 */
    record UserTranscript(@NonNull String transcript, @Nullable String itemId) implements YoRealtimeOutput {
        public UserTranscript {
            Objects.requireNonNull(transcript, "transcript");
        }
    }

    /** 用户发言转写流式增量（OpenAI Live Sessions 等支持实时字流式转写的协议使用）。 */
    record UserTranscriptDelta(@NonNull String delta, @Nullable String itemId) implements YoRealtimeOutput {
        public UserTranscriptDelta {
            Objects.requireNonNull(delta, "delta");
        }
    }

    /** 函数调用参数到齐。{@code arguments} 为 JSON 文本。 */
    record ToolCall(@NonNull String callId, @NonNull String name, @NonNull String arguments)
            implements YoRealtimeOutput {
        public ToolCall {
            Objects.requireNonNull(callId, "callId");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(arguments, "arguments");
        }
    }

    /** OpenAI Live 服务端发起后端委派（{@code session.delegation.created}），供客户端/宿主异步接管推理或工具。 */
    record DelegationCreated(
            @NonNull String delegationId,
            @NonNull String delegationType,
            @Nullable String target,
            @Nullable String payloadJson) implements YoRealtimeOutput {
        public DelegationCreated {
            Objects.requireNonNull(delegationId, "delegationId");
            Objects.requireNonNull(delegationType, "delegationType");
        }
    }

    /** OpenAI Live 后端委派任务已收敛完成（{@code session.delegation.completed}）。 */
    record DelegationCompleted(@NonNull String delegationId) implements YoRealtimeOutput {
        public DelegationCompleted {
            Objects.requireNonNull(delegationId, "delegationId");
        }
    }

    /** 一轮回答结束。 */
    record ResponseDone(@Nullable String status, @Nullable YoRealtimeUsage usage,
                        @Nullable String responseId) implements YoRealtimeOutput {
        public ResponseDone(@Nullable String status, @Nullable YoRealtimeUsage usage) {
            this(status, usage, null);
        }
    }

    /** 翻译增量（Qwen realtime 翻译模式）。 */
    record TranslationDelta(@NonNull String delta, @Nullable String targetLanguage) implements YoRealtimeOutput {
        public TranslationDelta {
            Objects.requireNonNull(delta, "delta");
        }
    }

    /** 服务端下发的实时会话续传句柄更新（如 Gemini Live {@code sessionResumptionUpdate}）。 */
    record ResumptionHandleUpdated(@NonNull String handle, boolean resumable) implements YoRealtimeOutput {
        public ResumptionHandleUpdated {
            Objects.requireNonNull(handle, "handle");
        }
    }

    /** 服务端即将结束当前连接的预告（如 Gemini Live {@code goAway}），供上层准备平滑换轨。 */
    record GoAway(long timeLeftMs, @Nullable String reason) implements YoRealtimeOutput {
        public GoAway {
            if (timeLeftMs < 0L) {
                timeLeftMs = 0L;
            }
        }
    }

    /** 会话失败。{@code message} 可直接面向界面展示，不含密钥。{@code retryAfterMs} 未提供时为 {@code -1}。 */
    record Failed(@NonNull YoAiErrorKind kind, @NonNull String message, long retryAfterMs)
            implements YoRealtimeOutput {
        public Failed(@NonNull YoAiErrorKind kind, @NonNull String message) {
            this(kind, message, -1L);
        }

        public Failed {
            Objects.requireNonNull(kind, "kind");
            Objects.requireNonNull(message, "message");
            if (retryAfterMs < 0L) {
                retryAfterMs = -1L;
            }
        }
    }

    /** 连接异常或由对端结束。本地主动 {@code close()} 之后不会再把这一条交给调用方。 */
    record Closed() implements YoRealtimeOutput {
    }
}
