package com.yovo.biz_agent.spi;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * 可插拔二级唤醒检测器 SPI（位于两级级联漏斗的 L2 阶段）：
 * <ul>
 *   <li>实现 A：端侧轻量 KWS（例如 Sherpa-ONNX 唤醒词引擎），零云端 Token 极速命中；</li>
 *   <li>实现 B：云端模型语义唤醒判定（无唤醒词自然对话，放行交由多模态模型判定是否开口）。</li>
 * </ul>
 */
public interface WakeupDetector {

    @NonNull
    String id();

    @NonNull
    Verdict evaluate(@NonNull AudioSegmentWithPreRoll segment, @NonNull WakeupContext context);

    default void reset() {
    }

    record AudioSegmentWithPreRoll(
            @NonNull byte[] pcm16Mono,
            int sampleRateHz,
            int preRollMs,
            float peakEnergy) {
        public AudioSegmentWithPreRoll {
            Objects.requireNonNull(pcm16Mono, "pcm16Mono");
        }
    }

    record WakeupContext(
            @NonNull String endpointId,
            @Nullable String targetAgentId,
            boolean physicalVadTriggered,
            long timestampMs) {
        public WakeupContext {
            Objects.requireNonNull(endpointId, "endpointId");
        }
    }

    sealed interface Verdict {
        /** 命中唤醒：可附带唤醒词标签与置信度，内核将携带 Pre-roll 立即切入 ACTIVE_DIALOG。 */
        record Accept(@Nullable String keyword, float confidence) implements Verdict {
        }

        /** 明确拒绝唤醒：丢弃本段并退回 ARMED_STANDBY。 */
        record Reject(@NonNull String reason) implements Verdict {
            public Reject {
                Objects.requireNonNull(reason, "reason");
            }
        }

        /** 需要更多音频帧才能做出判定。 */
        record Continue() implements Verdict {
            public static final Continue INSTANCE = new Continue();
        }
    }
}
