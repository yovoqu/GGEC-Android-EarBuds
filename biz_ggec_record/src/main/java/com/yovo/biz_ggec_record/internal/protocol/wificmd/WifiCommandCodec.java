package com.yovo.biz_ggec_record.internal.protocol.wificmd;

import com.yovo.biz_ggec_record.internal.protocol.BfFlags;
import com.yovo.biz_ggec_record.internal.protocol.BfFrame;
import com.yovo.biz_ggec_record.internal.protocol.RecordCommandTable.Biz;

import java.nio.charset.StandardCharsets;

/** WIFI (biz 3) command builders per AI pendant spec §3.4. */
public final class WifiCommandCodec {

    private WifiCommandCodec() {
    }

    private static BfFrame.Builder wifi(int cmd) {
        return BfFrame.build(Biz.WIFI.index, cmd);
    }

    /** CmdStatus (0)：查询 WiFi 状态。 */
    public static BfFrame status() {
        return wifi(0).build();
    }

    /** CmdStop (2)：仅断开 WiFi（关闭 STA 连接）。 */
    public static BfFrame stopWifi() {
        return wifi(2).build();
    }

    /** CmdHttpStop (4)：关闭 http server 并断开 WiFi。 */
    public static BfFrame httpStop() {
        return wifi(4).build();
    }

    /**
     * CmdStart (1) STA：JSON 仅 ssid/passwd（无 mode 字段，与 legacy STA 行为一致）。
     */
    public static BfFrame startSta(String ssid, String password) {
        return wifi(1).dataType(BfFlags.DATA_TYPE_JSON).data(utf8(staJson(ssid, password))).build();
    }

    /**
     * CmdHttpStart (3) STA：一条指令启动 WiFi 连接 + http server（§3.4.4），
     * 参数与 CmdStart 相同（ssid/passwd，无 mode 字段）。
     */
    public static BfFrame httpStartSta(String ssid, String password) {
        return wifi(3).dataType(BfFlags.DATA_TYPE_JSON).data(utf8(staJson(ssid, password))).build();
    }

    /** STA 配网 JSON：仅在有值时写入 ssid/passwd。 */
    private static String staJson(String ssid, String password) {
        StringBuilder json = new StringBuilder(64);
        json.append('{');
        boolean first = true;
        if (ssid != null && !ssid.isEmpty()) {
            json.append("\"ssid\":\"").append(escape(ssid)).append('"');
            first = false;
        }
        if (password != null && !password.isEmpty()) {
            if (!first) {
                json.append(',');
            }
            json.append("\"passwd\":\"").append(escape(password)).append('"');
        }
        json.append('}');
        return json.toString();
    }

    private static String escape(String s) {
        StringBuilder out = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '"' -> out.append("\\\"");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> out.append(c);
            }
        }
        return out.toString();
    }

    private static byte[] utf8(String s) {
        return s == null ? new byte[0] : s.getBytes(StandardCharsets.UTF_8);
    }
}
