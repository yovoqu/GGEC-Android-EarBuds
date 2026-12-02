package com.yovo.biz_ggec_cg.internal.center.protocol.aicmd;

import com.yovo.biz_ggec_cg.internal.center.protocol.BfFlags;
import com.yovo.biz_ggec_cg.internal.center.protocol.BfFrame;
import com.yovo.biz_ggec_cg.internal.center.protocol.CgCommandTable.Biz;

import java.nio.charset.StandardCharsets;

/** AI (biz 7) command builders per CG01 spec v1.51 §3.8. */
public final class AiCommandCodec {

    private AiCommandCodec() {
    }

    private static BfFrame.Builder ai(int cmd) {
        return BfFrame.build(Biz.AI.index, cmd);
    }

    public static BfFrame responseText(String text) {
        byte[] bytes = text == null ? new byte[0] : text.getBytes(StandardCharsets.UTF_8);
        return ai(1).dataType(BfFlags.DATA_TYPE_PLAIN_TEXT).data(bytes).build();
    }

    /** Phone network state IND (no response expected from device per §3.8.4). */
    public static BfFrame network(boolean online) {
        return ai(2).cmdType(BfFlags.CMD_TYPE_IND).dataType(BfFlags.DATA_TYPE_U8)
                .data((byte) (online ? 1 : 0)).build();
    }

    public static BfFrame timeoutSecondsGet() {
        return ai(3).build();
    }

    public static BfFrame timeoutSecondsSet(int seconds) {
        return ai(3).dataType(BfFlags.DATA_TYPE_U8).reqType(BfFlags.REQ_TYPE_SETTER)
                .data((byte) seconds).build();
    }

    public static BfFrame aiEnableGet() {
        return ai(4).build();
    }

    public static BfFrame aiEnableSet(boolean enabled) {
        return ai(4).dataType(BfFlags.DATA_TYPE_U8).reqType(BfFlags.REQ_TYPE_SETTER)
                .data((byte) (enabled ? 1 : 0)).build();
    }

    public static BfFrame aiSessionEnd() {
        return ai(5).build();
    }
}
