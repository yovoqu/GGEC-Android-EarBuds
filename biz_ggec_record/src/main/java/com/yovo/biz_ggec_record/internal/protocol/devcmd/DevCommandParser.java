package com.yovo.biz_ggec_record.internal.protocol.devcmd;

import com.yovo.biz_ggec_record.internal.protocol.JsonLite;
import com.yovo.biz_ggec_record.internal.protocol.model.RecordDevModels;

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
                return data != null && data.length > 0 ? new RecordDevModels.Battery(firstU8(data)) : null;
            case 5: // Charger
                return data != null && data.length > 0 ? new RecordDevModels.Charger(firstU8(data)) : null;
            case 2:  // Backlight
            case 3:  // Language
            case 7:  // TouchDetection (DJ01) / PromptVol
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
                return (data != null && data.length > 0) ? new RecordDevModels.IntValue(firstU8(data)) : null;
            case 12: // Storage
                return parseStorage(data);
            case 14: // BluetoothName
                return (data != null && data.length > 0)
                        ? new RecordDevModels.TextValue(new String(data, StandardCharsets.UTF_8)) : null;
            case 20: // DeviceId
                return parseDeviceId(data);
            default:
                return null;
        }
    }

    private static RecordDevModels.Info parseInfo(byte[] data) {
        if (data == null) {
            return new RecordDevModels.Info(-1, -1, "", "", "", "", "", "", "", "", "", 0, 0L,
                    0L, 0L, 0L, "");
        }
        Map<String, String> m = JsonLite.flatObject(new String(data, StandardCharsets.UTF_8));
        return new RecordDevModels.Info(
                JsonLite.getInt(m, "battery", -1),
                JsonLite.getInt(m, "charger", -1),
                parseVersionText(JsonLite.getString(m, "firmware", "")),
                parseVersionText(JsonLite.getString(m, "emmc_fw_version", "")),
                parseVersionText(JsonLite.getString(m, "isp_version", "")),
                parseVersionText(JsonLite.getString(m, "isp_build_no", "")),
                parseVersionText(JsonLite.getString(m, "build_no", "")),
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

    /**
     * 统一版本/构建号字段解码：同时接受 JSON 字符串（如 "1.0.0_261225"）与数字（如 5），
     * 将空串、"0"、"null" 统一规范为空串（表示未上报）。
     */
    private static String parseVersionText(String raw) {
        if (raw == null) {
            return "";
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty() || "0".equals(trimmed) || "null".equalsIgnoreCase(trimmed)) {
            return "";
        }
        return trimmed;
    }

    private static RecordDevModels.Storage parseStorage(byte[] data) {
        if (data == null) {
            return new RecordDevModels.Storage(0, 0, 0);
        }
        Map<String, String> m = JsonLite.flatObject(new String(data, StandardCharsets.UTF_8));
        return new RecordDevModels.Storage(
                JsonLite.getInt(m, "total", 0),
                JsonLite.getInt(m, "used", 0),
                JsonLite.getInt(m, "free", 0));
    }

    private static RecordDevModels.DeviceId parseDeviceId(byte[] data) {
        if (data == null) {
            return new RecordDevModels.DeviceId("", "");
        }
        Map<String, String> m = JsonLite.flatObject(new String(data, StandardCharsets.UTF_8));
        return new RecordDevModels.DeviceId(
                JsonLite.getString(m, "sn", ""),
                JsonLite.getString(m, "mac", ""));
    }

    private static RecordDevModels.LongValue parseU64(byte[] data) {
        if (data == null || data.length < 8) {
            return null;
        }
        long val = 0L;
        for (int i = 0; i < 8; i++) {
            val = (val << 8) | (data[i] & 0xFFL);
        }
        return new RecordDevModels.LongValue(val);
    }

    private static int firstU8(byte[] data) {
        return (data != null && data.length > 0) ? (data[0] & 0xFF) : -1;
    }
}
