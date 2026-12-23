package com.ggec.iot.domain.ai.voice;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.port.AiAudioRoute;

import java.util.Objects;

/** reducer 计算出的副作用。状态机不直接执行 IO，由 actor 按顺序执行。 */
public sealed interface VoiceCallEffect {

    /** 发布一次对外快照。 */
    record Publish() implements VoiceCallEffect {
    }

    /** 启动上行音频管线并绑定目标协议线速率（Hz）。 */
    record StartUplink(int wireSampleRateHz) implements VoiceCallEffect {
        public StartUplink {
            if (wireSampleRateHz <= 0) {
                throw new IllegalArgumentException("wireSampleRateHz must be positive");
            }
        }
    }

    /** 停止上行音频管线与采集。 */
    record StopUplink() implements VoiceCallEffect {
    }

    /** 上行闸门：仅当未静音且双工策略允许时打开；关闭时管线直接跳过重采样与网络发送。 */
    record SetUplinkEnabled(boolean enabled) implements VoiceCallEffect {
    }

    record StartPlayback(int sampleRateHz) implements VoiceCallEffect {
    }

    /** 激活系统双向通信音频路由。 */
    record ActivateAudioRoute() implements VoiceCallEffect {
    }

    /** 切换系统双向音频路由（蓝牙耳机 / 听筒 / 扬声器 / 静音）。 */
    record SelectAudioRoute(@NonNull AiAudioRoute route) implements VoiceCallEffect {
        public SelectAudioRoute {
            Objects.requireNonNull(route, "route");
        }
    }

    /** 释放系统双向通信音频路由，恢复系统默认音频模式。 */
    record ReleaseAudioRoute() implements VoiceCallEffect {
    }

    /** 写一段音频；带 itemId 才能在打断时截断到正确的条目。 */
    record PlayAudio(@NonNull byte[] pcm16, @Nullable String itemId, int contentIndex)
            implements VoiceCallEffect {
    }

    /**
     * 停止当前这一轮助手发言：本地停播 + （需要时）让服务端取消、截断或清空上行缓冲。
     *
     * @param cancelGeneration 服务端仍在生成时发送 {@code response.cancel}
     * @param clearUplink      是否清空服务端尚未断句的上行音频缓冲；全双工由服务端 VAD 触发插话时
     *                         必须为 {@code false}，以免把用户正在说的插话前半句清掉
     */
    record StopAssistant(boolean cancelGeneration, boolean clearUplink) implements VoiceCallEffect {
        public StopAssistant(boolean cancelGeneration) {
            this(cancelGeneration, true);
        }
    }

    record StopPlayback() implements VoiceCallEffect {
    }

    record CloseLink() implements VoiceCallEffect {
    }

    /** 本地播放排空后投递 {@link VoiceCallEvent.PlaybackDrained}。 */
    record ScheduleDrain(long delayMillis) implements VoiceCallEffect {
    }

    /** 原生全双工下行静音超时后投递 {@link VoiceCallEvent.OutputIdle}。 */
    record ScheduleOutputIdle(long delayMillis) implements VoiceCallEffect {
    }

    /** 将本地静音或半双工门禁变化同步给支持远端静音的会话协议。 */
    record SyncRemoteMute(boolean muted) implements VoiceCallEffect {
    }

    /**
     * 通话中切换双工模式时，通过 {@code session.update} 同步服务端断句与插话配置。
     */
    record SyncRemoteTurnDetection(boolean allowBargeIn, boolean manualTurnControl)
            implements VoiceCallEffect {
    }

    /** 手动提交当前上行音频缓冲并请求模型开口（PTT / 半双工手动断句）。 */
    record CommitUplink() implements VoiceCallEffect {
    }

    /** 向实时会话发送一条文本消息，可选立即触发模型回复。 */
    record SendTextMessage(boolean assistant, @NonNull String text, boolean triggerResponse)
            implements VoiceCallEffect {
        public SendTextMessage {
            Objects.requireNonNull(text, "text");
        }
    }
}
