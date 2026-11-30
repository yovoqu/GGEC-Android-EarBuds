package com.yovo.biz_ggec_cg.api;

import java.util.Objects;

/** CG01 scan contract. CG01 is identified by its BLE service UUID. */
public final class CgScan {

    private CgScan() {
    }

    /** CG01 BLE service UUID used for scan filtering. */
    public static final String SERVICE_UUID = "04000400-0000-1000-8000-009078563412";

    public record Filter(String serviceUuid) {
        public static Filter cg01() {
            return new Filter(SERVICE_UUID);
        }
    }

    /** A nearby device row. */
    public record Nearby(String address, String name, int rssi) {
        public Nearby {
            Objects.requireNonNull(address, "address");
        }
    }

    public enum ScanState {
        IDLE, SCANNING, STOPPED, FAILED
    }

    /** Scan callbacks. */
    public interface Listener {
        void onFound(Nearby device);

        default void onFinished() {
        }

        default void onFailed(String code) {
        }
    }
}
