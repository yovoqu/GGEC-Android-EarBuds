package com.yovo.lib_ai.realtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * 调用方送进实时会话的统上行指令。所有上行音频与会话控制均走 {@link YoRealtime.Connection#send}。
 *
 * <p>音频字节必须符合打开会话时声明的 {@link YoRealtimeConfig#inputWireFormat()}；
 * 重采样与本地输入源切换由调用方完成。</p>
 */
public sealed interface YoRealtimeInput {

    /** 一段已经按线上格式排好的音频载荷。所有权交给会话，会话不再修改此数组。 */
    record Audio(@NonNull byte[] pcm16) implements YoRealtimeInput {
        public Audio {
            Objects.requireNonNull(pcm16, "pcm16");
        }
    }

    /** 打断正在生成的回答（{@code response.cancel}）。 */
    record Cancel() implements YoRealtimeInput {
    }

    /**
     * 把对话史里用户没听到的那一段截掉（{@code conversation.item.truncate}）。
     * 实际听到毫秒数由调用方按硬件真实播放进度统计。
     */
    record Truncate(@NonNull String itemId, int contentIndex, int audioEndMs) implements YoRealtimeInput {
        public Truncate {
            Objects.requireNonNull(itemId, "itemId");
            if (itemId.isBlank()) {
                throw new IllegalArgumentException("itemId is required");
            }
            contentIndex = Math.max(0, contentIndex);
            audioEndMs = Math.max(0, audioEndMs);
        }
    }

    /** 这一句说完了。仅在关掉服务端 VAD、由调用方手动断句时使用。 */
    record Commit() implements YoRealtimeInput {
    }

    /** 丢掉还没提交的上行音频缓冲，避免残余半句被算进下一轮。 */
    record Clear() implements YoRealtimeInput {
    }

    /**
     * 从远端实时会话上下文中删除指定条目（{@code conversation.item.delete}）。
     * 用于静默陪伴观察期间丢弃非核心环境人声，避免其滞留在服务端上下文中污染后续对话。
     */
    record DeleteItem(@NonNull String itemId) implements YoRealtimeInput {
        public DeleteItem {
            Objects.requireNonNull(itemId, "itemId");
            if (itemId.isBlank()) {
                throw new IllegalArgumentException("itemId is required");
            }
        }
    }

    /** 请模型现在开口。多个工具结果都写回之后再发一次；可选附带单次指令覆写（OpenAI 支持）。 */
    record CreateResponse(@Nullable String instructions) implements YoRealtimeInput {
        public CreateResponse() {
            this(null);
        }
    }

    /** 写回一个函数结果，不立刻开口。多个函数一起说时先发多条，最后再发 {@link CreateResponse}。 */
    record ToolOutput(@NonNull String callId, @NonNull String output) implements YoRealtimeInput {
        public ToolOutput {
            Objects.requireNonNull(callId, "callId");
            if (callId.isBlank()) {
                throw new IllegalArgumentException("callId is required");
            }
            Objects.requireNonNull(output, "output");
        }
    }

    /** 通知服务端静音或取消静音上行输入（OpenAI Live Sessions 生效，其余方言忽略）。 */
    record MuteInput(boolean muted) implements YoRealtimeInput {
    }

    /**
     * OpenAI Live 运行期追加系统/护栏指令（{@code session.instructions.append}）。
     * {@code delegationId} 非空时关联指定客户端委派任务，为空时作用于当前全会话。
     */
    record AppendInstructions(@NonNull String content, @Nullable String delegationId) implements YoRealtimeInput {
        public AppendInstructions(@NonNull String content) {
            this(content, null);
        }

        public AppendInstructions {
            Objects.requireNonNull(content, "content");
            if (content.isBlank()) {
                throw new IllegalArgumentException("content must not be blank");
            }
        }
    }

    /**
     * OpenAI Live 向连续全双工语音流注入上下文/委派结果解说（{@code session.commentary.append}），
     * 模型将以自然口吻向用户转述该进展或结论。
     */
    record AppendCommentary(@NonNull String content, @Nullable String delegationId) implements YoRealtimeInput {
        public AppendCommentary(@NonNull String content) {
            this(content, null);
        }

        public AppendCommentary {
            Objects.requireNonNull(content, "content");
            if (content.isBlank()) {
                throw new IllegalArgumentException("content must not be blank");
            }
        }
    }

    /**
     * OpenAI Live 后台委派进行中向语音流注入思考/进度提示（{@code session.thinking.append}）。
     */
    record AppendThinking(@NonNull String content, @Nullable String delegationId) implements YoRealtimeInput {
        public AppendThinking(@NonNull String content) {
            this(content, null);
        }

        public AppendThinking {
            Objects.requireNonNull(content, "content");
            if (content.isBlank()) {
                throw new IllegalArgumentException("content must not be blank");
            }
        }
    }

    /**
     * 运行期动态更新会话参数（{@code session.update}）。
     * 用于通话中切换全双工/半双工（刷新 {@code turn_detection.interrupt_response}）、
     * 切换手动断句（PTT）或更新系统指令与工具集；为 {@code null} 的字段保持不变。
     */
    record UpdateSession(
            @Nullable YoRealtimeTurnDetection turnDetection,
            @Nullable String voice,
            @Nullable String instructions,
            @Nullable List<YoRealtimeTool> tools) implements YoRealtimeInput {
        public UpdateSession {
            tools = tools == null ? null : List.copyOf(tools);
        }

        @NonNull
        public static UpdateSession turnDetection(@NonNull YoRealtimeTurnDetection turnDetection) {
            return new UpdateSession(Objects.requireNonNull(turnDetection, "turnDetection"),
                    null, null, null);
        }
    }

    /**
     * 向实时会话注入一条文本消息（{@code conversation.item.create}）。
     * 支持统一会话上下文回放（{@code role = "user" | "assistant"}）以及通话中打字插话。
     */
    record TextMessage(@NonNull String role, @NonNull String text) implements YoRealtimeInput {
        public TextMessage {
            Objects.requireNonNull(role, "role");
            Objects.requireNonNull(text, "text");
            if (role.isBlank()) {
                throw new IllegalArgumentException("role must not be blank");
            }
            if (text.isBlank()) {
                throw new IllegalArgumentException("text must not be blank");
            }
        }
    }

    /**
     * 注入一张图片到实时会话上下文（如 AI 吊坠拍照画面）。
     * OpenAI Realtime 编码为 {@code conversation.item.create(input_image)}，
     * 通义 Omni-Realtime 编码为 {@code input_image_buffer.append}。
     */
    record Image(@NonNull byte[] data, @NonNull String mimeType) implements YoRealtimeInput {
        public Image(@NonNull byte[] jpegBytes) {
            this(jpegBytes, "image/jpeg");
        }

        public Image {
            Objects.requireNonNull(data, "data");
            Objects.requireNonNull(mimeType, "mimeType");
            if (data.length == 0) {
                throw new IllegalArgumentException("image data must not be empty");
            }
            if (mimeType.isBlank()) {
                throw new IllegalArgumentException("mimeType is required");
            }
            data = data.clone();
        }
    }
}
