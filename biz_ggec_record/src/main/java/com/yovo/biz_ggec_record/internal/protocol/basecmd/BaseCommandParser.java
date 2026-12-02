package com.yovo.biz_ggec_record.internal.protocol.basecmd;

import com.yovo.biz_ggec_record.internal.protocol.JsonLite;
import com.yovo.biz_ggec_record.internal.protocol.model.RecordDevModels;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/** BASE (biz 0) response parser. Mirrors BizBaseParser. */
public final class BaseCommandParser {

    private BaseCommandParser() {
    }

    public static Object parse(int cmd, byte[] data) {
        if (cmd == 1 && data != null && data.length > 0) {
            Map<String, String> m = JsonLite.flatObject(new String(data, StandardCharsets.UTF_8));
            return new RecordDevModels.BondAck(
                    JsonLite.getString(m, "btmac", ""),
                    JsonLite.getString(m, "btname", ""),
                    JsonLite.getString(m, "result", ""));
        }
        if (cmd == 3) {
            int sid = (data != null && data.length > 0) ? (data[0] & 0xFF) : 0;
            return new RecordDevModels.HeartBeat(sid);
        }
        return null;
    }
}
