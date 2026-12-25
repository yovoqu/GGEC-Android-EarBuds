package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.session.AgentDuplex;
import com.yovo.biz_agent.model.model.ModelRef;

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

    record AudioFocusChanged(boolean focused) implements SessionSignal {
    }

    record PowerModeChanged(boolean lowPower) implements SessionSignal {
    }
}
