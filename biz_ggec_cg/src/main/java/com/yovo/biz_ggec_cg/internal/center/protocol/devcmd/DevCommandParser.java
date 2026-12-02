package com.yovo.biz_ggec_cg.internal.center.protocol.devcmd;

import com.yovo.biz_ggec_cg.internal.center.protocol.JsonLite;
import com.yovo.biz_ggec_cg.internal.center.protocol.model.CgDevModels;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/** DEV (biz 1) response & indication parser per CG01 spec v1.51 §3.2. */
public final class DevCommandParser {

    private DevCommandParser() {
    }

    public static Object parse(int cmd, byte[] data) {
        switch (cmd) {
            case 0: // Info
                return parseInfo(data);
            case 1: // Time (U64 ms)
                return parseU64(data);
            case 4: // Battery
                return data != null && data.length > 0 ? new CgDevModels.Battery(firstU8(data)) : null;
            case 5: // Charger
                return data != null && data.length > 0 ? new CgDevModels.Charger(firstU8(data)) : null;
            case 2:  // Backlight
            case 3:  // Language
            case 7:  // PromptVol
            case 8:  // EQMode
            case 9:  // GameMode
            case 10: // StandbyTime
            case 11: // PrivacyMode
            case 13: // HallDetection
            case 15: // IndicatorLight
            case 16: // AutoPhoto
            case 17: // OcclusionDetection
            case 18: // Temperature
            case 19: // HallStatus
                return (data != null && data.length > 0) ? new CgDevModels.IntValue(firstU8(data)) : null;
            case 12: // Storage
                return parseStorage(data);
            case 14: // BluetoothName
                return (data != null && data.length > 0)
                        ? new CgDevModels.TextValue(new String(data, StandardCharsets.UTF_8)) : null;
            case 20: // DeviceId
                return parseDeviceId(data);
            default:
                return null;
        }
    }

    private static CgDevModels.Info parseInfo(byte[] data) {
        if (data == null) {
            return new CgDevModels.Info(-1, -1, "", "", "", 0, 0, "", "", "", "", 0, 0L,
                    0L, 0L, 0L, "");
        }
        Map<String, String> m = JsonLite.flatObject(new String(data, StandardCharsets.UTF_8));
        return new CgDevModels.Info(
                JsonLite.getInt(m, "battery", -1),
                JsonLite.getInt(m, "charger", -1),
                JsonLite.getString(m, "firmware", ""),
                JsonLite.getString(m, "emmc_fw_version", ""),
                JsonLite.getString(m, "isp_version", ""),
                JsonLite.getInt(m, "isp_build_no", 0),
                JsonLite.getInt(m, "build_no", 0),
                JsonLite.getString(m, "model", ""),
                JsonLite.getString(m, "sn", ""),
                JsonLite.getString(m, "bt_addr", ""),
                JsonLite.getString(m, "bt_name", ""),
                JsonLite.getInt(m, "bt_status", 0),
                JsonLite.getLong(m, "time", 0L),
                JsonLite.getLong(m, "total", 0L),
                JsonLite.getLong(m, "used", 0L),
                JsonLite.getLong(m, "free", 0L),
                JsonLite.getString(m, "verification", ""));
    }

    private static CgDevModels.Storage parseStorage(byte[] data) {
        if (data == null) {
            return new CgDevModels.Storage(0, 0, 0);
        }
        Map<String, String> m = JsonLite.flatObject(new String(data, StandardCharsets.UTF_8));
        return new CgDevModels.Storage(
                JsonLite.getInt(m, "total", 0),
                JsonLite.getInt(m, "used", 0),
                JsonLite.getInt(m, "free", 0));
    }

    private static CgDevModels.DeviceId parseDeviceId(byte[] data) {
        if (data == null) {
            return new CgDevModels.DeviceId("", "");
        }
        Map<String, String> m = JsonLite.flatObject(new String(data, StandardCharsets.UTF_8));
        return new CgDevModels.DeviceId(
                JsonLite.getString(m, "sn", ""),
                JsonLite.getString(m, "mac", ""));
    }

    private static CgDevModels.LongValue parseU64(byte[] data) {
        if (data == null || data.length < 8) {
            return null;
        }
        long val = 0L;
        for (int i = 0; i < 8; i++) {
            val = (val << 8) | (data[i] & 0xFFL);
        }
        return new CgDevModels.LongValue(val);
    }

    private static int firstU8(byte[] data) {
        return (data != null && data.length > 0) ? (data[0] & 0xFF) : -1;
    }
}
