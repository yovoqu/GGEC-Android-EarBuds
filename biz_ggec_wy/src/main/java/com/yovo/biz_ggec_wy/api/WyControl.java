package com.yovo.biz_ggec_wy.api;

import com.yovo.biz_ggec_wy.api.WyDevice.Battery;
import com.yovo.biz_ggec_wy.api.WyDevice.Info;
import com.yovo.biz_ggec_wy.api.WyDevice.Radios;
import com.yovo.biz_ggec_wy.api.WyDevice.Snapshot;

/**
 * WY 连接与设备交互。
 */
public final class WyControl {

    private WyControl() {
    }

    /** 当前连接的对端身份。 */
    public record Peer(String modelId, Radios radios) {
        public static Peer none() {
            return new Peer("", Radios.none());
        }
    }

    public enum State {
        IDLE, CONNECTING, READY, DISCONNECTED
    }

    public sealed interface Value {
        record Toggle(boolean enabled) implements Value {
        }

        record Level(int value) implements Value {
        }

        record Choice(String optionId) implements Value {
        }
    }

    public sealed interface Action {
        record StartStreamRecord() implements Action {
        }

        record StopStreamRecord() implements Action {
        }

        record Reboot() implements Action {
        }

        record Rename(String name) implements Action {
        }

        /** 同步设备状态（WY01：查询三部分电量 99 EC 80 00 01 00 12 34）。 */
        record SyncDeviceState() implements Action {
        }
    }

    public interface Callback {
        /**
         * 命令已下发/设备已受理（进入处理中），最终结果仍以 {@link #onResult} 为准。
         * 默认空实现：不关心中间阶段的调用方无需改动。
         */
        default void onStarted() {
        }

        void onResult(Outcome<Void> result);
    }

    public sealed interface Outcome<T> {
        record Ok<T>(T value) implements Outcome<T> {
        }

        record Err<T>(Failure failure) implements Outcome<T> {
        }
    }

    public enum Failure {
        BLUETOOTH_DISABLED, PERMISSION_DENIED, SCAN_FAILED, TIMEOUT, DISCONNECTED, NOT_READY,
        REJECTED, UNSUPPORTED_CAPABILITY, DEVICE_ERROR, INTERNAL_ERROR, CLASSIC_NOT_CONNECTED
    }

    public interface Listener {
        default void onConnectionChanged(State state, Failure failure) {
        }

        default void onSnapshotChanged(Snapshot snapshot) {
        }

        default void onDeviceEvent(Event event) {
        }
    }

    public interface EventListener {
        void onDeviceEvent(Event event);
    }

    public sealed interface Event {
        record BatteryChanged(Battery battery) implements Event {
        }

        record DeviceInfoChanged(Info info) implements Event {
        }

        record RemoteStreamStop() implements Event {
        }
    }
}
