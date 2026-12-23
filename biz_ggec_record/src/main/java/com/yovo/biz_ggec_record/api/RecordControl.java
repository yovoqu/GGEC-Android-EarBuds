package com.yovo.biz_ggec_record.api;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_ggec_record.model.RecordAvStatus;
import com.yovo.biz_ggec_record.model.RecordDeviceInfo;
import com.yovo.biz_ggec_record.model.RecordDeviceRecordStatus;
import com.yovo.biz_ggec_record.model.RecordWifiStatus;

import java.util.Objects;

/**
 * Record 规范化连接、读写控制、结果回执与主动上报事件契约（对齐 HS/WY Biz 规范）。
 */
public final class RecordControl {

    private RecordControl() {
    }

    public record Peer(@NonNull String modelId, @NonNull RecordDevice.Radios radios) {
        public Peer {
            modelId = modelId == null ? "" : modelId;
            radios = radios == null ? RecordDevice.Radios.none() : radios;
        }

        @NonNull
        public static Peer none() {
            return new Peer("", RecordDevice.Radios.none());
        }
    }

    public enum State {
        IDLE, CONNECTING, READY, DISCONNECTED
    }

    public sealed interface Value {
        record Toggle(boolean enabled) implements Value {
        }
    }

    public sealed interface Action {
        record FactoryReset() implements Action {
        }

        record Rename(@NonNull String name) implements Action {
            public Rename {
                Objects.requireNonNull(name, "name");
            }
        }

        record SyncDeviceState() implements Action {
        }

        record StartRecord() implements Action {
        }

        record StopRecord() implements Action {
        }
    }

    public interface Callback {
        default void onStarted() {
        }

        void onResult(@NonNull Outcome<Void> result);
    }

    public sealed interface Outcome<T> {
        record Ok<T>(@Nullable T value) implements Outcome<T> {
        }

        record Err<T>(@NonNull Failure failure) implements Outcome<T> {
            public Err {
                Objects.requireNonNull(failure, "failure");
            }
        }
    }

    public enum Failure {
        NOT_READY,
        DISCONNECTED,
        TIMEOUT,
        REJECTED,
        UNSUPPORTED_CAPABILITY,
        DEVICE_ERROR,
        INTERNAL_ERROR
    }

    public interface Listener {
        default void onConnectionChanged(@NonNull State state, @Nullable Failure failure) {
        }

        default void onSnapshotChanged(@NonNull RecordDevice.Snapshot snapshot) {
        }

        default void onDeviceEvent(@NonNull Event event) {
        }
    }

    public interface EventListener {
        void onDeviceEvent(@NonNull Event event);
    }

    public sealed interface Event {
        record DeviceInfoChanged(@NonNull RecordDeviceInfo info) implements Event {
        }

        record AvStatusChanged(@NonNull RecordAvStatus status) implements Event {
        }

        record WifiStatusChanged(@NonNull RecordWifiStatus status) implements Event {
        }

        record RecordStatusChanged(@NonNull RecordDeviceRecordStatus status) implements Event {
        }

        record AiSessionOpenRequested(int sessionId, int avType) implements Event {
        }

        record AiSessionStopRequested(int sessionId, int reason) implements Event {
        }

        record AiSessionStatusChanged(int status) implements Event {
        }

        record AiEnableChanged(boolean enabled) implements Event {
        }

        record AiSessionDisconnected() implements Event {
        }
    }
}
