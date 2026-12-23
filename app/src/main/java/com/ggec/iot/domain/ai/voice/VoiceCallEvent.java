package com.ggec.iot.domain.ai.voice;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.model.AiFailure;
import com.ggec.iot.domain.ai.port.AiAudioRoute;
import com.ggec.iot.domain.ai.port.AiAudioRouteSnapshot;

import java.util.Objects;

/**
 * 通话状态机唯一的输入事件。所有事件都走同一串行执行器。
 */
public sealed interface VoiceCallEvent {

    /** 用户按下通话。 */
    record Start() implements VoiceCallEvent {
    }

    /** 链路握手完成，并携带协商确定的上行线速率，可以开启上行音频管线。 */
    record Opened(int inputWireRateHz, boolean nativeFullDuplex) implements VoiceCallEvent {
        public Opened(int inputWireRateHz) {
            this(inputWireRateHz, false);
        }

        public Opened {
            if (inputWireRateHz <= 0) {
                throw new IllegalArgumentException("inputWireRateHz must be positive");
            }
        }
    }

    /** 服务端判定有人开口。 */
    record SpeechStarted() implements VoiceCallEvent {
    }

    /** 服务端判定这一句说完了。 */
    record SpeechStopped() implements VoiceCallEvent {
    }

    /** 服务端已提交一段用户语音缓冲，携带 itemId 供多轮字幕按序占位。 */
    record InputCommitted(@Nullable String itemId) implements VoiceCallEvent {
    }

    /** 服务端开始生成新一轮响应，用于多轮与打断场景的响应隔离。 */
    record ResponseCreated(@Nullable String responseId) implements VoiceCallEvent {
    }

    /** 用户发言转写文本（整句定稿）。 */
    record UserTranscript(@NonNull String transcript, @Nullable String itemId)
            implements VoiceCallEvent {
        public UserTranscript {
            Objects.requireNonNull(transcript, "transcript");
        }
    }

    /** 用户发言转写流式增量。 */
    record UserTranscriptDelta(@NonNull String delta, @Nullable String itemId)
            implements VoiceCallEvent {
        public UserTranscriptDelta {
            Objects.requireNonNull(delta, "delta");
        }
    }

    /** 助手文字增量。 */
    record AssistantText(@NonNull String delta, @Nullable String responseId)
            implements VoiceCallEvent {
        public AssistantText(@NonNull String delta) {
            this(delta, null);
        }
    }

    /**
     * 助手音频块。
     *
     * @param sampleRateHz 下行 PCM16 采样率
     * @param itemId       服务端给这一条回答的 id，打断时用它定位要截断的条目；老网关可能为空
     * @param contentIndex 同一 item 内的音频序号
     * @param audible      该块音频是否包含可听语音能量（连续流协议下区分有效说话与静音填充）
     * @param responseId   所属响应 id，用于过滤已打断响应的在途残余帧
     */
    record AssistantAudio(@NonNull byte[] pcm16, int sampleRateHz,
                          @Nullable String itemId, int contentIndex,
                          boolean audible, @Nullable String responseId) implements VoiceCallEvent {
        public AssistantAudio(@NonNull byte[] pcm16, int sampleRateHz,
                              @Nullable String itemId, int contentIndex,
                              boolean audible) {
            this(pcm16, sampleRateHz, itemId, contentIndex, audible, null);
        }

        public AssistantAudio(@NonNull byte[] pcm16, int sampleRateHz,
                              @Nullable String itemId, int contentIndex) {
            this(pcm16, sampleRateHz, itemId, contentIndex, true, null);
        }
    }

    /** 原生全双工会话下行音频持续静音超时，从 SPEAKING 回到 LISTENING。 */
    record OutputIdle() implements VoiceCallEvent {
    }

    /** 服务端说这一轮生成完了。不代表本地播完了。 */
    record ResponseDone(@Nullable String responseId) implements VoiceCallEvent {
        public ResponseDone() {
            this(null);
        }
    }

    /** 本地播放队列已排空。 */
    record PlaybackDrained() implements VoiceCallEvent {
    }

    /** 上行管线节流上报的瞬时电平（0..1），专供界面声场波纹展示。 */
    record CaptureLevel(float level) implements VoiceCallEvent {
    }

    /** 本地输入静音开关控制（独立门禁，不影响 AI 对话）。 */
    record SetMicMuted(boolean micMuted) implements VoiceCallEvent {
    }

    /** 用户主动切换双工模式（全双工/半双工）。 */
    record SetDuplex(@NonNull VoiceDuplex duplex) implements VoiceCallEvent {
    }

    /** 切换双向音频路由（蓝牙耳机 / 听筒 / 扬声器 / 静音）。 */
    record SelectAudioRoute(@NonNull AiAudioRoute route) implements VoiceCallEvent {
        public SelectAudioRoute {
            Objects.requireNonNull(route, "route");
        }
    }

    /** 路由器通知当前路由或蓝牙耳机可用性发生变化。 */
    record AudioRouteChanged(@NonNull AiAudioRouteSnapshot route) implements VoiceCallEvent {
        public AudioRouteChanged {
            Objects.requireNonNull(route, "route");
        }
    }

    /**
     * THINKING 等不到服务端回答的超时。
     *
     * <p>这不是服务端事件：由 actor 的定时调度器在本轮进入 THINKING 时排期、离开时撤销，
     * 因此它只在同一个 THINKING 之内有效，不会跨轮误伤。</p>
     */
    record Timeout() implements VoiceCallEvent {
    }

    /** 用户主动插话。 */
    record Interrupt() implements VoiceCallEvent {
    }

    /** 半双工 / 按住说话（PTT）模式下用户显式提交本句结束。 */
    record CommitTurn() implements VoiceCallEvent {
    }

    /** 通话中注入一条文本消息并请求模型回复（统一语音+文本交互）。 */
    record SendText(@NonNull String text) implements VoiceCallEvent {
        public SendText {
            Objects.requireNonNull(text, "text");
        }
    }

    /** 通话中新增一条图片消息（例如 AI 记录仪/吊坠拍照回传），同步显示在字幕流中。 */
    record ImageMessage(@NonNull byte[] data, @NonNull String mimeType,
                        @Nullable String caption) implements VoiceCallEvent {
        public ImageMessage {
            Objects.requireNonNull(data, "data");
            Objects.requireNonNull(mimeType, "mimeType");
            data = data.clone();
        }
    }

    /** 挂断。 */
    record Stop() implements VoiceCallEvent {
    }

    /** 链路或设备报错。 */
    record Failed(@NonNull AiFailure failure) implements VoiceCallEvent {
    }
}
