package com.yovo.biz_ggec_cg.internal.center.protocol.devcmd;

import com.yovo.biz_ggec_cg.internal.center.protocol.JsonLite;
import com.yovo.biz_ggec_cg.internal.center.protocol.model.CgDevModels;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/** DEV (biz 1) response parser. Branch set mirrors DevConfigCmdParser 1:1. */
public final class DevCommandParser {

    private DevCommandParser() {
    }

    public static Object parse(int cmd, byte[] data) {
        switch (cmd) {
            case 0: // Info
                return parseInfo(data);
            case 4: // Battery
                return new CgDevModels.Battery(firstU8(data));
            case 5: // Charger
                return new CgDevModels.Charger(firstU8(data));
            case 9: // GameMode
            case 11: // PrivacyMode
            case 13: // WearDetection
            case 16: // AutoPhoto
                return new CgDevModels.IntValue(firstU8(data));
            case 12: // Storage
                return parseStorage(data);
            default:
                return null; // Time / PromptVol / EQ / Backlight / Language / Indicator / Name -> ACK
        }
    }

    private static CgDevModels.Info parseInfo(byte[] data) {
        if (data == null) {
            return new CgDevModels.Info(-1, -1, "", "", "", 0, 0, "", "", "", "", 0, 0L);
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
                JsonLite.getLong(m, "time", 0L));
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

    private static int firstU8(byte[] data) {
        return (data != null && data.length > 0) ? (data[0] & 0xFF) : -1;
    }
}
