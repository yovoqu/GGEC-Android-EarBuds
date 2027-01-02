package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.media.AudioOutputProfile;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.session.AgentTurnPolicy;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.wakeup.ProactiveHelpDomain;

import java.util.Arrays;
import java.util.Objects;

/**
 * 投递给活跃实时会话的四平面原子控制原语（对标 LiveKit Agents v1 / Google ADK / OpenAI Agents SDK / XiaoZhi）：
 * <ul>
 *   <li><b>Plane A 媒体流</b>：{@link AttachAudioStream} / {@link DetachAudioStream} / {@link AttachMediaSource} / {@link DetachMediaSource} / {@link SwitchAudioOutput}；</li>
 *   <li><b>Plane B 用户活动与内容</b>：{@link ActivityStart} / {@link ActivityEnd} / {@link ActivityCancel} / {@link SendContent}；</li>
 *   <li><b>Plane C 抢占与挂起控制</b>：{@link Interrupt} / {@link SetMuted} / {@link SetPaused}；</li>
 *   <li><b>Plane D 运行期热配置</b>：{@link SwitchMode} / {@link SetTurnPolicy} / {@link SwitchModel} / {@link AudioFocusChanged} / {@link PowerModeChanged}。</li>
 * </ul>
 */
public sealed interface SessionSignal {

    // ---- Plane A: Media Stream I/O ----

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

    /** 挂载任意模态的统一媒体感知源（图像/视频/文档/传感遥测）。 */
    record AttachMediaSource(@NonNull MediaInputSource source) implements SessionSignal {
        public AttachMediaSource {
            Objects.requireNonNull(source, "source");
        }
    }

    /** 卸载指定 sourceId 的媒体感知源。 */
    record DetachMediaSource(@NonNull String sourceId) implements SessionSignal {
        public DetachMediaSource {
            Objects.requireNonNull(sourceId, "sourceId");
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

    // ---- Plane B: Explicit User Activity & Content Input ----

    /**
     * 显式开始一次用户语音活动窗口（UI 按住 / 物理键按下 / 手动回合起点）。
     *
     * @param sourceId            触发来源标识
     * @param turnToken           可选回合关联令牌，防止旧回合延迟到达的结束信号错配
     * @param interruptIfSpeaking 若助手正在生成/播报，是否立刻原子打断抢麦
     */
    record ActivityStart(
            @NonNull String sourceId,
            @Nullable String turnToken,
            boolean interruptIfSpeaking) implements SessionSignal {
        public ActivityStart {
            Objects.requireNonNull(sourceId, "sourceId");
        }

        public ActivityStart(@NonNull String sourceId) {
            this(sourceId, null, true);
        }
    }

    /**
     * 显式结束当前用户语音活动窗口并提交给云端生成回答（若尚未建连则自动排队等待握手后提交）。
     *
     * @param sourceId             触发来源标识
     * @param turnToken            回合关联令牌
     * @param instructionsOverride 可选单轮覆写指令
     * @param closeAfterReply      本轮回复硬件播空后是否自动回收逻辑会话
     */
    record ActivityEnd(
            @NonNull String sourceId,
            @Nullable String turnToken,
            @Nullable String instructionsOverride,
            boolean closeAfterReply) implements SessionSignal {
        public ActivityEnd {
            Objects.requireNonNull(sourceId, "sourceId");
        }

        public ActivityEnd(@NonNull String sourceId, boolean closeAfterReply) {
            this(sourceId, null, null, closeAfterReply);
        }
    }

    /** 显式取消当前用户语音活动窗口（如上滑取消/误触），清空缓冲且不触发回答。 */
    record ActivityCancel(
            @NonNull String sourceId,
            @Nullable String turnToken) implements SessionSignal {
        public ActivityCancel {
            Objects.requireNonNull(sourceId, "sourceId");
        }

        public ActivityCancel(@NonNull String sourceId) {
            this(sourceId, null);
        }
    }

    /** 向活跃实时会话直投结构化文本消息并立即触发回答（不经音频缓冲）。 */
    record SendContent(
            @NonNull String sourceId,
            @NonNull String text) implements SessionSignal {
        public SendContent {
            Objects.requireNonNull(sourceId, "sourceId");
            Objects.requireNonNull(text, "text");
        }
    }

    /**
     * System 2（慢脑深思 / 后台异步任务）成果回注信号：
     * 仅以系统级指令引导 System 1 平滑口播，绝不伪造 {@code Role.USER} 对话气泡；
     * 若当前 System 1 正忙、静音或暂停，则自动挂入待投递队列，待回合回落 {@code IDLE} 后顺序播报并消费洞见。
     */
    record DeliverSystem2Insight(
            @NonNull String taskId,
            @NonNull String source,
            @NonNull String summary,
            int urgency) implements SessionSignal {
        public DeliverSystem2Insight {
            Objects.requireNonNull(taskId, "taskId");
            Objects.requireNonNull(source, "source");
            Objects.requireNonNull(summary, "summary");
        }
    }

    /**
     * 主动陪伴提醒（连续多模态感知触发）语音耳语与单源落盘信号：
     * 严格独立于 {@link DeliverSystem2Insight}，以显式强类型承载领域与可选触发帧原图，
     * 落盘时以 {@link com.yovo.biz_agent.model.session.AgentMessage.MessageOrigin#PROACTIVE_COMPANION} 标识。
     */
    record DeliverProactiveCompanion(
            @NonNull String eventId,
            @NonNull ProactiveHelpDomain domain,
            @NonNull String composedMessage,
            int urgency,
            @Nullable byte[] triggerImageBytes,
            @Nullable String triggerImageMimeType) implements SessionSignal {
        public DeliverProactiveCompanion(
                @NonNull String eventId,
                @NonNull ProactiveHelpDomain domain,
                @NonNull String composedMessage,
                int urgency) {
            this(eventId, domain, composedMessage, urgency, null, null);
        }

        public DeliverProactiveCompanion {
            Objects.requireNonNull(eventId, "eventId");
            Objects.requireNonNull(domain, "domain");
            Objects.requireNonNull(composedMessage, "composedMessage");
            if (triggerImageBytes != null && triggerImageBytes.length > 0) {
                triggerImageBytes = triggerImageBytes.clone();
                triggerImageMimeType = (triggerImageMimeType != null && !triggerImageMimeType.isBlank())
                        ? triggerImageMimeType.trim()
                        : "image/jpeg";
            } else {
                triggerImageBytes = null;
                triggerImageMimeType = null;
            }
        }

        @Override
        @Nullable
        public byte[] triggerImageBytes() {
            return triggerImageBytes != null ? triggerImageBytes.clone() : null;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) {
                return true;
            }
            if (!(o instanceof DeliverProactiveCompanion other)) {
                return false;
            }
            return urgency == other.urgency
                    && eventId.equals(other.eventId)
                    && domain == other.domain
                    && composedMessage.equals(other.composedMessage)
                    && Arrays.equals(triggerImageBytes, other.triggerImageBytes)
                    && Objects.equals(triggerImageMimeType, other.triggerImageMimeType);
        }

        @Override
        public int hashCode() {
            int result = Objects.hash(eventId, domain, composedMessage, urgency, triggerImageMimeType);
            result = 31 * result + Arrays.hashCode(triggerImageBytes);
            return result;
        }
    }

    // ---- Plane C: Preemption & Suspension Control ----

    /** 独立一等原子打断原语：取消当前云端生成、截断播放项并清空本地硬件播报队列，不强制开启新录音。 */
    record Interrupt() implements SessionSignal {
    }

    /** 仅静音/取消静音麦克风上行（不停止助手播报，不停止媒体感知）。 */
    record SetMuted(boolean muted) implements SessionSignal {
    }

    /**
     * 暂停/恢复陪伴逻辑会话（对标 Meta Live AI / Grok / Gemini Live）：
     * 暂停期间零音视频上行、停播、抑制主动发言；热保温超时后自动休眠物理连接并保留续传句柄与上下文。
     */
    record SetPaused(boolean paused) implements SessionSignal {
    }

    // ---- Plane D: Runtime Policy Reconfiguration ----

    /** 原地无缝切换实时会话模式（如 AMBIENT_COMPANION <-> INTERACTIVE_CALL），零断连更新 VAD/指令/工具集。 */
    record SwitchMode(
            @NonNull RealtimeSessionMode mode,
            @Nullable AgentTurnPolicy turnPolicyOverride) implements SessionSignal {
        public SwitchMode {
            Objects.requireNonNull(mode, "mode");
        }
    }

    record SetTurnPolicy(@NonNull AgentTurnPolicy turnPolicy) implements SessionSignal {
        public SetTurnPolicy {
            Objects.requireNonNull(turnPolicy, "turnPolicy");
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
