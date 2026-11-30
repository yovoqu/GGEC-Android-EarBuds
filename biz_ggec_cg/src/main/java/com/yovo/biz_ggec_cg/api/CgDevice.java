package com.yovo.biz_ggec_cg.api;

import com.yovo.biz_ggec_cg.api.CgControl.State;
import com.yovo.biz_ggec_cg.api.CgControl.Value;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;

/**
 * CG01 device information and supported features. Project / form / model / capability are declared
 * only here. CG01 is a glasses product: {@link Type#GLASSES}.
 */
public final class CgDevice {

    private CgDevice() {
    }

    public record Project(String projectId, String displayName) {
    }

    /** Device form. Declared per model, never derived from the project. */
    public enum Type {
        GLASSES
    }

    public record Product(String modelId, String displayName, String projectId,
                          Type deviceType, Set<Capability> capabilities) {
    }

    /**
     * Dual-radio identity. Empty string means "not reported yet" — never fill one side with the other.
     * {@code bleAddress}/{@code bleName} are the LE identity used for scan/GATT;
     * {@code classicAddress}/{@code classicName} come from GlassInfo bt_addr/bt_name.
     */
    public record Radios(String bleAddress, String bleName, String classicAddress, String classicName) {
        public static Radios none() {
            return new Radios("", "", "", "");
        }
    }

    public enum Capability {
        // DEV
        CONNECTION, DEVICE_INFO, BATTERY, CHARGER, TIME, BACKLIGHT, LANGUAGE,
        EQ_MODE, GAME_MODE, PROMPT_VOLUME, STANDBY_TIME, PRIVACY_MODE, STORAGE,
        WEAR_DETECT, BLUETOOTH_NAME, INDICATOR_LIGHT, AUTO_PHOTO,
        // CAMERA (later slices)
        CAMERA_SNAP, CAMERA_VIDEO, CAMERA_LIVE, CAMERA_SCAN, CAMERA_THUMB, CAMERA_ALBUM, CAMERA_DELETE,
        // RECORD (later slices)
        RECORD_LOCAL, RECORD_LIST, RECORD_TRANSFER, KEY_SETTINGS,
        // AI / NETWORK / SYSTEM
        AI_VOICE, AI_CHAT, WIFI_TRANSFER, OTA, FACTORY_RESET, DEBUG_LOG
    }

    public enum Group {
        DEVICE, CAMERA, RECORD, AI, NETWORK, ABOUT
    }

    /** LEVEL must carry a range; GATE only gates an ability. */
    public enum Form {
        TOGGLE, LEVEL, CHOICE, ACTION, GATE
    }

    public record Option(String optionId, String title) {
    }

    public record Range(int min, int max, int step, OptionalInt neutral) {
        public static Range of(int min, int max, int step) {
            return new Range(min, max, step, OptionalInt.empty());
        }
    }

    public record Feature(Capability capability, String title, Group group, Form kind,
                          List<Option> options, Optional<Range> range) {
    }

    /** Battery level + charger state. Unknown level uses {@link #UNKNOWN_LEVEL}. */
    public record Battery(int level, int chargerState) {
        public static final int UNKNOWN_LEVEL = -1;

        public static Battery unknown() {
            return new Battery(UNKNOWN_LEVEL, -1);
        }
    }

    /** Device information (GlassInfo). Unreported fields use the UNKNOWN_* constants. */
    public record Info(String firmware, String emmcFirmware, String ispVersion, String model,
                       String sn, String btAddress, String btName, long deviceTime) {
        public static final String UNKNOWN = "";

        public static Info unknown() {
            return new Info(UNKNOWN, UNKNOWN, UNKNOWN, UNKNOWN, UNKNOWN, UNKNOWN, UNKNOWN, 0L);
        }
    }

    /** Session snapshot. Unreported capabilities are simply absent from {@code values}. */
    public record Snapshot(State connection, Battery battery, Info deviceInfo,
                           Map<Capability, Value> values) {
        public static Snapshot idle() {
            return new Snapshot(State.IDLE, Battery.unknown(), Info.unknown(), Map.of());
        }
    }
}
