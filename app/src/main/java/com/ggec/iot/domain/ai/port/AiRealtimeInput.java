package com.ggec.iot.domain.ai.port;

import androidx.annotation.NonNull;

import java.util.Objects;

/**
 * 送进实时链路的数据。所有控制指令与音频数据统一封装为输入命令。
 */
public sealed interface AiRealtimeInput {

    /** 一段 PCM16。{@code sampleRateHz} 是这段字节自己的速率。 */
    record Audio(@NonNull byte[] pcm16, int sampleRateHz) implements AiRealtimeInput {
        public Audio {
            Objects.requireNonNull(pcm16, "pcm16");
            if (sampleRateHz <= 0) {
                throw new IllegalArgumentException("sampleRateHz must be positive");
            }
        }
    }

    /** 打断正在生成的回答。连接保持。 */
    record Cancel() implements AiRealtimeInput {
    }

    /**
     * 把服务端对话史里用户还没听到的那一段截掉。
     *
     * @param itemId       服务端条目 id
     * @param contentIndex 同一 item 内的音频序号
     * @param audioEndMs   用户实际听到的毫秒数
     */
    record Truncate(@NonNull String itemId, int contentIndex, int audioEndMs)
            implements AiRealtimeInput {
        public Truncate {
            Objects.requireNonNull(itemId, "itemId");
            if (itemId.isBlank()) {
                throw new IllegalArgumentException("itemId must not be blank");
            }
            if (contentIndex < 0 || audioEndMs < 0) {
                throw new IllegalArgumentException("contentIndex and audioEndMs must be >= 0");
            }
        }
    }

    /**
     * 丢掉还没被服务端断句的上行缓冲。
     *
     * <p>用户插话时用它：已经送上去了半句话，如果不丢，服务端会把这段和下一段拼在一起，
     * 于是下一轮的回答里出现上一句的残余。</p>
     */
    record Clear() implements AiRealtimeInput {
    }

    /** 通知服务端静音或取消静音上行输入（支持原生全双工协议时生效）。 */
    record MuteInput(boolean muted) implements AiRealtimeInput {
    }

    /** 手动提交当前上行音频缓冲（按住说话 PTT 或半双工显式断句时使用）。 */
    record Commit() implements AiRealtimeInput {
    }

    /**
     * 运行期动态同步服务端断句与插话策略（{@code session.update}）。
     *
     * @param allowBargeIn      全双工下允许服务端 VAD 主动打断生成；半双工为 false
     * @param manualTurnControl true 表示关闭服务端 VAD（由客户端显式 Commit）
     */
    record UpdateTurnDetection(boolean allowBargeIn, boolean manualTurnControl)
            implements AiRealtimeInput {
    }

    /**
     * 向实时会话上下文注入一条文本消息（用于语音↔文本统一会话历史回放或通话中打字插话）。
     */
    record TextMessage(boolean assistant, @NonNull String text) implements AiRealtimeInput {
        public TextMessage {
            Objects.requireNonNull(text, "text");
            if (text.isBlank()) {
                throw new IllegalArgumentException("text must not be blank");
            }
        }
    }

    /** 写回 Function Calling 工具执行结果（JSON 文本）。 */
    record ToolOutput(@NonNull String callId, @NonNull String output) implements AiRealtimeInput {
        public ToolOutput {
            Objects.requireNonNull(callId, "callId");
            Objects.requireNonNull(output, "output");
            if (callId.isBlank()) {
                throw new IllegalArgumentException("callId must not be blank");
            }
        }
    }

    /** 请求模型立即生成一轮回复（通常在写回 ToolOutput / Image 后调用）。 */
    record CreateResponse() implements AiRealtimeInput {
    }

    /** 向实时对话上下文注入一张图片（例如 AI 吊坠拍摄的最新画面）。 */
    record Image(@NonNull byte[] data, @NonNull String mimeType) implements AiRealtimeInput {
        public Image {
            Objects.requireNonNull(data, "data");
            Objects.requireNonNull(mimeType, "mimeType");
            if (data.length == 0) {
                throw new IllegalArgumentException("image data must not be empty");
            }
            if (mimeType.isBlank()) {
                throw new IllegalArgumentException("mimeType must not be blank");
            }
            data = data.clone();
        }
    }
}
