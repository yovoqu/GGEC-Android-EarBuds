package com.ggec.iot.ui.device.home;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.device.model.DeviceFailure;

import java.util.Objects;

/**
 * 设备首页显式页面状态机（单一真相源）：替代过去靠 {@code !title.isEmpty()} 拼凑的隐式状态。
 *
 * <p>确保「首次无设备空态」「有历史台账但未连接」「点击回连/切换的连接中」「首帧同步中」「完全就绪」
 * 与「连接失败可重试」六种场景各具清晰且可感知的视觉表现。</p>
 */
public sealed interface DeviceHomePhase {

    /** 台账为空（首次使用或已遗忘全部设备）。 */
    record EmptyNoDevices() implements DeviceHomePhase {
    }

    /** 台账非空但当前无活跃会话：展示焦点设备的离线概览与一键回连入口。 */
    record DisconnectedWithRoster(@NonNull String targetKey) implements DeviceHomePhase {
        public DisconnectedWithRoster {
            Objects.requireNonNull(targetKey, "targetKey");
        }
    }

    /** 正在连接或回连目标设备：展示雷达脉冲、呼吸状态点、取消连接与功能骨架占位。 */
    record Connecting(@NonNull String targetKey) implements DeviceHomePhase {
        public Connecting {
            Objects.requireNonNull(targetKey, "targetKey");
        }
    }

    /** 蓝牙通道已就绪，正在拉取首帧电量与能力状态。 */
    record Syncing(@NonNull String targetKey) implements DeviceHomePhase {
        public Syncing {
            Objects.requireNonNull(targetKey, "targetKey");
        }
    }

    /** 设备在线且已同步完成，全功能可交互。 */
    record Ready(@NonNull String targetKey) implements DeviceHomePhase {
        public Ready {
            Objects.requireNonNull(targetKey, "targetKey");
        }
    }

    /** 连接或回连失败：保留目标设备上下文，展示失败原因与一键重试入口。 */
    record ConnectFailed(@NonNull String targetKey,
                         @NonNull DeviceFailure failure) implements DeviceHomePhase {
        public ConnectFailed {
            Objects.requireNonNull(targetKey, "targetKey");
            Objects.requireNonNull(failure, "failure");
        }
    }

    default boolean isEmpty() {
        return this instanceof EmptyNoDevices;
    }

    default boolean isConnecting() {
        return this instanceof Connecting;
    }

    default boolean isSyncing() {
        return this instanceof Syncing;
    }

    default boolean isReady() {
        return this instanceof Ready;
    }

    default boolean isOnline() {
        return this instanceof Syncing || this instanceof Ready;
    }

    default boolean isFailed() {
        return this instanceof ConnectFailed;
    }

    /** 当前焦点设备的台账 key；无设备空态返回空串。 */
    @NonNull
    default String targetKey() {
        if (this instanceof DisconnectedWithRoster d) {
            return d.targetKey();
        }
        if (this instanceof Connecting c) {
            return c.targetKey();
        }
        if (this instanceof Syncing s) {
            return s.targetKey();
        }
        if (this instanceof Ready r) {
            return r.targetKey();
        }
        if (this instanceof ConnectFailed f) {
            return f.targetKey();
        }
        return "";
    }
}
