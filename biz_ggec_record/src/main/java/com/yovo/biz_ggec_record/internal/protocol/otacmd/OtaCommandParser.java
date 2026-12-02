package com.yovo.biz_ggec_record.internal.protocol.otacmd;

import com.yovo.biz_ggec_record.internal.protocol.JsonLite;
import com.yovo.biz_ggec_record.internal.protocol.model.RecordOtaModels;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/** OTA (biz 2) indication parser per CG01 spec v1.51 §3.3. */
public final class OtaCommandParser {

    private OtaCommandParser() {
    }

    public static Object parse(int cmd, byte[] data) {
        switch (cmd) {
            case 6: // IspStatus (JSON)
                if (data == null || data.length == 0) {
                    return null;
                }
                Map<String, String> m = JsonLite.flatObject(new String(data, StandardCharsets.UTF_8));
                return new RecordOtaModels.IspStatus(
                        JsonLite.getString(m, "file", ""),
                        JsonLite.getInt(m, "progress", 0));
            case 7: // Status (S8)
                return data != null && data.length > 0
                        ? new RecordOtaModels.BesStatus((byte) data[0]) : null;
            case 8: // IspVerify (U8)
                return data != null && data.length > 0
                        ? new RecordOtaModels.IspVerify(data[0] & 0xFF) : null;
            default:
                return null;
        }
    }
}
