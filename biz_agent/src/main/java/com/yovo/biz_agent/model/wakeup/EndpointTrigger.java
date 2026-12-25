package com.yovo.biz_agent.model.wakeup;

import androidx.annotation.NonNull;

import java.util.Objects;

/**
 * 设备无关的统一触发信号契约（将按键/指令、物理 VAD、持续环境流、定时例程统一收敛为平台级 Trigger）。
 */
public sealed interface EndpointTrigger {

    enum StopReason {
        USER_REQUESTED,
        ENDPOINT_RELEASED,
        TIMEOUT,
        DISCONNECTED
    }

    /** 1. 显式发起会话（UI 点击、终端指令、按键/手势）。 */
    record SessionStart(
            @NonNull String endpointId,
            boolean singleTurn,
            boolean interactiveUi) implements EndpointTrigger {
        public SessionStart {
            Objects.requireNonNull(endpointId, "endpointId");
        }
    }

    /** 1b. 显式结束会话。 */
    record SessionStop(
            @NonNull String endpointId,
            @NonNull StopReason reason) implements EndpointTrigger {
        public SessionStop {
            Objects.requireNonNull(endpointId, "endpointId");
            Objects.requireNonNull(reason, "reason");
        }
    }

    /** 2. 物理/端侧 VAD 信号状态变化（统一设备无关契约；standaloneAudio 表示本次物理触发携带独立音频流）。 */
    record PhysicalVadActive(
            @NonNull String endpointId,
            boolean speaking,
            float confidence,
            boolean standaloneAudio) implements EndpointTrigger {
        public PhysicalVadActive(@NonNull String endpointId, boolean speaking, float confidence) {
            this(endpointId, speaking, confidence, false);
        }

        public PhysicalVadActive {
            Objects.requireNonNull(endpointId, "endpointId");
        }
    }

    /** 3. 持续环境感知流状态变化。 */
    record AmbientStreamState(
            @NonNull String endpointId,
            boolean audioActive,
            boolean visualActive) implements EndpointTrigger {
        public AmbientStreamState {
            Objects.requireNonNull(endpointId, "endpointId");
        }
    }

    /** 4. 外部或后台例程主动事件（Heartbeat / 慢任务完成 / 显著视觉变化）。 */
    record ProactiveEvent(
            @NonNull String source,
            @NonNull String payloadJson,
            int urgency) implements EndpointTrigger {
        public ProactiveEvent {
            Objects.requireNonNull(source, "source");
            Objects.requireNonNull(payloadJson, "payloadJson");
        }
    }

    /** 5. 终端离线或断连。 */
    record EndpointDisconnected(@NonNull String endpointId) implements EndpointTrigger {
        public EndpointDisconnected {
            Objects.requireNonNull(endpointId, "endpointId");
        }
    }
}
