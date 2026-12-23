package com.ggec.iot.ui.device.find;

import androidx.annotation.NonNull;

import java.util.Objects;

/**
 * 查找设备页显式状态机：区分「未连接」「静息待触发」「左/右耳响铃中」。
 */
public sealed interface FindDevicePhase {

    enum RingSide {
        LEFT,
        RIGHT
    }

    /** 设备未连接，无法触发查找响铃。 */
    record Disconnected() implements FindDevicePhase {
    }

    /** 设备在线，等待用户点击左耳或右耳开始响铃。 */
    record Idle() implements FindDevicePhase {
    }

    /** 指定侧耳机正在响铃，页面展示声波扩散与醒目停止按钮。 */
    record Ringing(@NonNull RingSide side) implements FindDevicePhase {
        public Ringing {
            Objects.requireNonNull(side, "side");
        }
    }

    default boolean isInteractive() {
        return !(this instanceof Disconnected);
    }

    default boolean isRinging(@NonNull RingSide side) {
        return this instanceof Ringing ringing && ringing.side() == side;
    }

    default boolean isRinging() {
        return this instanceof Ringing;
    }
}
