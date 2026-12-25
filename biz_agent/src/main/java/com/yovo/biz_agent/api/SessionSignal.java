package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.media.AudioOutputProfile;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.session.AgentDuplex;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;

import java.util.Objects;

/** 投递给活跃实时会话的纯抽象运行信号（零硬件/设备词汇）。 */
public sealed interface SessionSignal {

    record AttachAudioStream(@NonNull AudioInputStream stream) implements SessionSignal {
        public AttachAudioStream {
            Objects.requireNonNull(stream, "stream");
        }
    }

    record DetachAudioStream(@NonNull String streamId) implements SessionSignal {
        public DetachAudioStream {
            Objects.requireNonNull(streamId, "streamId");
        }
    }

    record AttachVisualStream(@NonNull VisualInputStream stream) implements SessionSignal {
        public AttachVisualStream {
            Objects.requireNonNull(stream, "stream");
        }
    }

    record DetachVisualStream(@NonNull String streamId) implements SessionSignal {
        public DetachVisualStream {
            Objects.requireNonNull(streamId, "streamId");
        }
    }

    /** Agent 层公共一等原语：在 AI 流运行期间发送强制打断用户即时消息（不绑定任何设备或模式）。 */
    record InstantMessage(@NonNull InstantMessageSignal signal) implements SessionSignal {
        public InstantMessage {
            Objects.requireNonNull(signal, "signal");
        }
    }

    /** 显式开始一轮直接提问（打断当前播报 + 绕过本地静音门控）。 */
    record BeginExplicitTurn() implements SessionSignal {
    }

    /** 显式结束当前直接提问并提交音频，可附带是否等待本轮播完自动回收。 */
    record EndExplicitTurn(boolean autoCloseAfterReply) implements SessionSignal {
    }

    /** 手动断句提交（半双工 PTT）。 */
    record CommitTurn(@Nullable String instructionsOverride) implements SessionSignal {
    }

    record Interrupt() implements SessionSignal {
    }

    record SetMuted(boolean muted) implements SessionSignal {
    }

    /** 原地无缝切换当前实时会话模式（如 AMBIENT_COMPANION <-> INTERACTIVE_CALL），零断连更新 VAD/指令/工具集。 */
    record SwitchMode(
            @NonNull RealtimeSessionMode mode,
            @Nullable AgentDuplex duplexOverride) implements SessionSignal {
        public SwitchMode {
            Objects.requireNonNull(mode, "mode");
        }
    }

    record SetDuplex(@NonNull AgentDuplex duplex) implements SessionSignal {
        public SetDuplex {
            Objects.requireNonNull(duplex, "duplex");
        }
    }

    record SubmitText(@NonNull String text) implements SessionSignal {
        public SubmitText {
            Objects.requireNonNull(text, "text");
        }
    }

    record SwitchModel(@NonNull ModelRef modelRef) implements SessionSignal {
        public SwitchModel {
            Objects.requireNonNull(modelRef, "modelRef");
        }
    }

    /** 原子切换实时输出声道配置与音频播报端（与输入源切换保持 AEC / 路由一致）。 */
    record SwitchAudioOutput(
            @NonNull AudioOutputProfile profile,
            @NonNull AudioOutputSink sink) implements SessionSignal {
        public SwitchAudioOutput {
            Objects.requireNonNull(profile, "profile");
            Objects.requireNonNull(sink, "sink");
        }
    }

    record AudioFocusChanged(boolean focused) implements SessionSignal {
    }

    record PowerModeChanged(boolean lowPower) implements SessionSignal {
    }
}
