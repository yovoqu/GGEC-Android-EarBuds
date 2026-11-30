package com.yovo.biz_ggec_cg.internal.center.protocol.basecmd;

import com.yovo.biz_ggec_cg.internal.center.protocol.BfFlags;
import com.yovo.biz_ggec_cg.internal.center.protocol.BfFrame;
import com.yovo.biz_ggec_cg.internal.center.protocol.CgCommandTable.Biz;

import java.nio.charset.StandardCharsets;

/** BASE (biz 0) command builders. Flags mirror the legacy BaseCmdImpl 1:1 (no setter bit on bond). */
public final class BaseCommandCodec {

    private BaseCommandCodec() {
    }

    private static BfFrame.Builder base(int cmd) {
        return BfFrame.build(Biz.BASE.index, cmd);
    }

    public static BfFrame version() {
        return base(0).build();
    }

    public static BfFrame bond(String uuid, String model, long timestampMs) {
        String json = "{\"uuid\":\"" + esc(uuid) + "\",\"type\":\"android\",\"model\":\""
                + esc(model) + "\",\"timestamp\":" + timestampMs + "}";
        return base(1).dataType(BfFlags.DATA_TYPE_JSON)
                .data(json.getBytes(StandardCharsets.UTF_8)).build();
    }

    public static BfFrame unbond(String uuid) {
        return base(2).dataType(BfFlags.DATA_TYPE_PLAIN_TEXT)
                .data(uuid.getBytes(StandardCharsets.UTF_8)).build();
    }

    public static BfFrame heartBeat() {
        return base(3).build();
    }

    private static String esc(String s) {
        if (s == null) {
            return "";
        }
        return s.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
