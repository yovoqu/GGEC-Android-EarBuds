package com.yovo.biz_ggec_cg.internal.center.protocol.aicmd;

import com.yovo.biz_ggec_cg.internal.center.protocol.model.CgAiModels;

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
                        ? new CgAiModels.TextEvent(new String(data, StandardCharsets.UTF_8)) : null;
            case 2: // CmdNetwork
                return data != null && data.length > 0
                        ? new CgAiModels.NetworkState((data[0] & 0xFF) != 0) : null;
            case 3: // CmdTimeoutSeconds
                return data != null && data.length > 0
                        ? new CgAiModels.TimeoutSeconds(data[0] & 0xFF) : null;
            case 4: // CmdAiEnable
                return data != null && data.length > 0
                        ? new CgAiModels.AiEnabled((data[0] & 0xFF) != 0) : null;
            default:
                return null;
        }
    }
}
