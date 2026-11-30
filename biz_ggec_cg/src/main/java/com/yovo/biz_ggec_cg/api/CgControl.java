package com.yovo.biz_ggec_cg.api;

/** CG01 connection state, write/action results, failure classification and command callback contract. */
public final class CgControl {

    private CgControl() {
    }

    public enum State {
        IDLE, CONNECTING, READY, FAILED
    }

    /** Classified failure only; user-facing text lives in the UI resource layer. */
    public enum Failure {
        NOT_READY,
        CONNECT_FAILED,
        DEVICE_NOT_FOUND,
        PROTOCOL_ERROR,
        TIMEOUT,
        IO,
        UNSUPPORTED,
        INVALID_ARGUMENT,
        INTERNAL
    }

    public record Outcome(boolean ok, Failure failure) {
        public static Outcome success() {
            return new Outcome(true, null);
        }

        public static Outcome fail(Failure failure) {
            return new Outcome(false, failure);
        }
    }

    public enum ResultCode {
        SUCCESS, FAILED, TIMEOUT, UNSUPPORTED
    }

    /** Command completion callback; {@code message} carries diagnostic/error symbol if failed. */
    public interface CommandCallback {
        void onCompleted(ResultCode code, Object data, String message);
    }

    /** Strongly-typed capability value aligned with APP domain control values. */
    public sealed interface Value permits Value.Toggle, Value.Level, Value.Choice, Value.Text {
        record Toggle(boolean enabled) implements Value {
        }

        record Level(int value) implements Value {
        }

        record Choice(String optionId) implements Value {
        }

        record Text(String text) implements Value {
        }
    }

    /** Snapshot/state observer. */
    public interface Listener {
        void onStateChanged(State state);

        default void onSnapshotChanged(CgDevice.Snapshot snapshot) {
        }
    }
}
