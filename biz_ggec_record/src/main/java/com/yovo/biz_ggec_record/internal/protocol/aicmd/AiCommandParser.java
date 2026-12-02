package com.yovo.biz_ggec_record.internal.protocol.aicmd;

import com.yovo.biz_ggec_record.internal.protocol.model.RecordAiModels;

import java.nio.charset.StandardCharsets;

/** AI (biz 7) response & indication parser per CG01 spec v1.51 §3.8. */
public final class AiCommandParser {

    private AiCommandParser() {
    }

    public static Object parse(int cmd, byte[] data) {
        switch (cmd) {
            case 0: // CmdRequest
            case 1: // CmdResponse
                return data != null && data.length > 0
                        ? new RecordAiModels.TextEvent(new String(data, StandardCharsets.UTF_8)) : null;
            case 2: // CmdNetwork
                return data != null && data.length > 0
                        ? new RecordAiModels.NetworkState((data[0] & 0xFF) != 0) : null;
            case 3: // CmdTimeoutSeconds
                return data != null && data.length > 0
                        ? new RecordAiModels.TimeoutSeconds(data[0] & 0xFF) : null;
            case 4: // CmdAiEnable
                return data != null && data.length > 0
                        ? new RecordAiModels.AiEnabled((data[0] & 0xFF) != 0) : null;
            default:
                return null;
        }
    }
}
