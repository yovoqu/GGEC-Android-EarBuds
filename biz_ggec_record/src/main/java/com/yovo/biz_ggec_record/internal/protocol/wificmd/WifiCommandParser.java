package com.yovo.biz_ggec_record.internal.protocol.wificmd;

import com.yovo.biz_ggec_record.internal.protocol.JsonLite;
import com.yovo.biz_ggec_record.internal.protocol.model.RecordWifiModels;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/** WIFI (biz 3) response & indication parser per AI pendant spec §3.4. */
public final class WifiCommandParser {

    private WifiCommandParser() {
    }

    public static Object parse(int cmd, byte[] data) {
        switch (cmd) {
            case 0: // Status
                return parseStatus(data);
            case 1: // Start ACK
                return parseStartAck(data);
            default:
                return null;
        }
    }

    private static RecordWifiModels.WifiStatus parseStatus(byte[] data) {
        if (data == null || data.length == 0) {
            return null;
        }
        Map<String, String> m = JsonLite.flatObject(new String(data, StandardCharsets.UTF_8));
        return new RecordWifiModels.WifiStatus(
                JsonLite.getString(m, "mode", ""),
                JsonLite.getString(m, "status", ""),
                JsonLite.getString(m, "cause", ""),
                JsonLite.getString(m, "httpd", ""),
                JsonLite.getString(m, "ssid", ""),
                JsonLite.getString(m, "passwd", ""),
                JsonLite.getString(m, "ip", ""));
    }

    private static RecordWifiModels.WifiStartAck parseStartAck(byte[] data) {
        if (data == null || data.length == 0) {
            return null;
        }
        Map<String, String> m = JsonLite.flatObject(new String(data, StandardCharsets.UTF_8));
        return new RecordWifiModels.WifiStartAck(
                JsonLite.getString(m, "mac", ""),
                JsonLite.getString(m, "ssid", ""),
                JsonLite.getString(m, "passwd", ""));
    }
}
