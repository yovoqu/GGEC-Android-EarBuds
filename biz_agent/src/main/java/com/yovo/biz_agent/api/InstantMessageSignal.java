package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * Agent 对话内核的公共一等原语 ——「用户即时消息（InstantMessage）」：
 * <p>定义：在 AI 流运行过程中，用户通过强制打断方式主动向 Agent 发送消息的设备无关契约。
 * 属于 Agent 对话执行层（非唤醒层），不绑定任何具体硬件、不绑定运行模式、不强绑 VAD；
 * UI 按压 AI 形象、设备物理 VAD 信号、模型 VAD 命中或文本输入均可作为其上游触发源。</p>
 */
public sealed interface InstantMessageSignal {

    enum Priority {
        NORMAL,
        /** 最高优先级：立即打断当前播报、暂停大图、强开音频闸门并绕过静默/冷却必答。 */
        HIGH_INTERRUPT
    }

    /** 开始采集一条语音即时消息（如按住 AI 形象 / 物理 VAD 按下）。 */
    record BeginAudio(
            @NonNull String sourceId,
            @NonNull Priority priority) implements InstantMessageSignal {
        public BeginAudio(@NonNull String sourceId) {
            this(sourceId, Priority.HIGH_INTERRUPT);
        }

        public BeginAudio {
            Objects.requireNonNull(sourceId, "sourceId");
            Objects.requireNonNull(priority, "priority");
        }
    }

    /** 结束采集并立即提交给云端 AI 获取必答回复，可附带播报排空后是否自动停流。 */
    record CommitAudio(
            @NonNull String sourceId,
            @Nullable String directiveOverride,
            boolean autoStopStreamAfterReply) implements InstantMessageSignal {
        public CommitAudio(@NonNull String sourceId, boolean autoStopStreamAfterReply) {
            this(sourceId, null, autoStopStreamAfterReply);
        }

        public CommitAudio {
            Objects.requireNonNull(sourceId, "sourceId");
        }
    }

    /** 取消正在采集的即时消息（如上滑取消 / 误触过短），不触发云端回复。 */
    record Cancel(@NonNull String sourceId) implements InstantMessageSignal {
        public Cancel {
            Objects.requireNonNull(sourceId, "sourceId");
        }
    }

    /** 发送一条完整文本即时消息（通话页打字 / 后台高优事件）。 */
    record SubmitText(
            @NonNull String sourceId,
            @NonNull String text) implements InstantMessageSignal {
        public SubmitText {
            Objects.requireNonNull(sourceId, "sourceId");
            Objects.requireNonNull(text, "text");
        }
    }
}
