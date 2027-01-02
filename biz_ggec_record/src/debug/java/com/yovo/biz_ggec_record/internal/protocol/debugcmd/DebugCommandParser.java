package com.yovo.biz_ggec_record.internal.protocol.debugcmd;

import com.yovo.biz_ggec_record.internal.protocol.model.RecordDebugModels;

import java.nio.charset.StandardCharsets;

/** DEBUG (biz 4) response parser per CG01 spec v1.51 §3.5. Debug-variant only. */
public final class DebugCommandParser {

    private DebugCommandParser() {
    }

    public static Object parse(int cmd, byte[] data) {
        switch (cmd) {
            case 5: // EmmcLog
                return data != null && data.length > 0
                        ? new RecordDebugModels.EmmcLogState((data[0] & 0xFF) != 0) : null;
            case 7: // TransferLog
                return data != null ? new RecordDebugModels.BinaryPayload(data) : null;
            case 10: // ProductionTest
                return data != null && data.length > 0
                        ? new RecordDebugModels.TextResult(new String(data, StandardCharsets.UTF_8)) : null;
            case 11: // GetLogList
                return data != null && data.length > 0
                        ? new RecordDebugModels.RawJson(new String(data, StandardCharsets.UTF_8)) : null;
            default:
                return null;
        }
    }
}
