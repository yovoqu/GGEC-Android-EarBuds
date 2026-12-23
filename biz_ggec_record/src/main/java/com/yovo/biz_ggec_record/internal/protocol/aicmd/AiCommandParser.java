package com.yovo.biz_ggec_record.internal.protocol.aicmd;

import com.yovo.biz_ggec_record.internal.protocol.JsonLite;
import com.yovo.biz_ggec_record.internal.protocol.model.RecordAiModels;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/** AI (biz 7) request, response & indication parser per CG01 AI Pendant spec v1.04 §3.8. */
public final class AiCommandParser {

    private AiCommandParser() {
    }

    public static Object parse(int cmd, byte[] data) {
        if (data == null || data.length == 0) {
            return null;
        }
        switch (cmd) {
            case 0: // CmdAiSessionOpen (REQ JSON from device)
                return parseSessionOpen(data);
            case 1: // CmdAiSessionStop (REQ JSON from device)
                return parseSessionStop(data);
            case 2: // CmdNetwork (IND U8)
                return new RecordAiModels.NetworkState((data[0] & 0xFF) != 0);
            case 3: // CmdAiSessionStatus (ACK/IND U8: 0=idle, 1=active)
                return new RecordAiModels.SessionStatus(data[0] & 0xFF);
            case 4: // CmdAiEnable (ACK/IND U8: 0=off, 1=on)
                return new RecordAiModels.AiEnabled((data[0] & 0xFF) != 0);
            default:
                return null;
        }
    }

    private static RecordAiModels.SessionOpenReq parseSessionOpen(byte[] data) {
        Map<String, String> m = JsonLite.flatObject(new String(data, StandardCharsets.UTF_8));
        return new RecordAiModels.SessionOpenReq(
                JsonLite.getInt(m, "session_id", -1),
                JsonLite.getInt(m, "av_type", 0));
    }

    private static RecordAiModels.SessionStopReq parseSessionStop(byte[] data) {
        Map<String, String> m = JsonLite.flatObject(new String(data, StandardCharsets.UTF_8));
        return new RecordAiModels.SessionStopReq(
                JsonLite.getInt(m, "session_id", -1),
                JsonLite.getInt(m, "reason", 0));
    }
}
