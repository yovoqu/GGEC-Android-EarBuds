package com.yovo.biz_agent.model.wakeup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.media.MediaModality;

import java.util.Objects;
import java.util.Set;

/**
 * 设备无关的统一触发信号契约（将指令、物理 VAD、多模态持续感知流、主动事件统一收敛为平台级 Trigger）。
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

    /** 2. 物理/端侧 VAD 信号状态变化（standaloneAudio 表示本次物理触发携带独立音频流）。 */
    record PhysicalVadActive(
            @NonNull String endpointId,
            boolean speaking,
            float confidence,
            boolean standaloneAudio,
            @Nullable String turnToken) implements EndpointTrigger {

        public PhysicalVadActive(@NonNull String endpointId, boolean speaking, float confidence) {
            this(endpointId, speaking, confidence, false, null);
        }

        public PhysicalVadActive {
            Objects.requireNonNull(endpointId, "endpointId");
        }
    }

    /** 3. 持续环境感知流状态变化（严格模态泛化，不再硬编码视觉布尔位）。 */
    record AmbientStreamState(
            @NonNull String endpointId,
            @NonNull Set<MediaModality> activeModalities) implements EndpointTrigger {

        public AmbientStreamState {
            Objects.requireNonNull(endpointId, "endpointId");
            activeModalities = Set.copyOf(Objects.requireNonNull(activeModalities, "activeModalities"));
        }

        public boolean isActive() {
            return !activeModalities.isEmpty();
        }

        public boolean hasModality(@NonNull MediaModality modality) {
            return activeModalities.contains(modality);
        }
    }

    /** 4. 外部或后台例程主动事件（Heartbeat / System 2 完成 / 显著环境变化）。 */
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
