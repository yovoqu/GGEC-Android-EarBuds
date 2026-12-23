package com.yovo.biz_ggec_record.internal.protocol.aicmd;

import com.yovo.biz_ggec_record.internal.protocol.BfFlags;
import com.yovo.biz_ggec_record.internal.protocol.BfFrame;
import com.yovo.biz_ggec_record.internal.protocol.RecordCommandTable.Biz;

/** AI (biz 7) command builders per CG01 AI Pendant spec v1.04 §3.8. */
public final class AiCommandCodec {

    private AiCommandCodec() {
    }

    private static BfFrame.Builder ai(int cmd) {
        return BfFrame.build(Biz.AI.index, cmd);
    }

    /** ACK for device-initiated CmdAiSessionOpen (cmd 0). */
    public static BfFrame aiSessionOpenAck(int sid, int ver, int bizVer) {
        return ai(0).sid(sid).ver(ver).bizVer(bizVer)
                .cmdType(BfFlags.CMD_TYPE_ACK)
                .dataType(BfFlags.DATA_TYPE_NONE)
                .build();
    }

    /** NCK for device-initiated CmdAiSessionOpen (cmd 0) carrying a U8 error code. */
    public static BfFrame aiSessionOpenNck(int sid, int ver, int bizVer, int errorCode) {
        return ai(0).sid(sid).ver(ver).bizVer(bizVer)
                .cmdType(BfFlags.CMD_TYPE_NCK)
                .dataType(BfFlags.DATA_TYPE_U8)
                .data((byte) (errorCode & 0xFF))
                .build();
    }

    /** ACK for device-initiated CmdAiSessionStop (cmd 1). */
    public static BfFrame aiSessionStopAck(int sid, int ver, int bizVer) {
        return ai(1).sid(sid).ver(ver).bizVer(bizVer)
                .cmdType(BfFlags.CMD_TYPE_ACK)
                .dataType(BfFlags.DATA_TYPE_NONE)
                .build();
    }

    /** NCK for device-initiated CmdAiSessionStop (cmd 1) carrying a U8 error code. */
    public static BfFrame aiSessionStopNck(int sid, int ver, int bizVer, int errorCode) {
        return ai(1).sid(sid).ver(ver).bizVer(bizVer)
                .cmdType(BfFlags.CMD_TYPE_NCK)
                .dataType(BfFlags.DATA_TYPE_U8)
                .data((byte) (errorCode & 0xFF))
                .build();
    }

    /** Phone network state IND (no response expected from device per §3.8.4, flag = 0x31). */
    public static BfFrame network(boolean online) {
        return ai(2).cmdType(BfFlags.CMD_TYPE_IND).dataType(BfFlags.DATA_TYPE_U8)
                .data((byte) (online ? 1 : 0)).build();
    }

    /** Query current AI session status (cmd 3, REQ NONE -> ACK U8 0/1). */
    public static BfFrame aiSessionStatusGet() {
        return ai(3).cmdType(BfFlags.CMD_TYPE_REQ)
                .reqType(BfFlags.REQ_TYPE_GETTER)
                .dataType(BfFlags.DATA_TYPE_NONE)
                .build();
    }

    /** Query current AI enable switch (cmd 4, GET U8). */
    public static BfFrame aiEnableGet() {
        return ai(4).build();
    }

    /** Set AI enable switch (cmd 4, SET U8 0/1). */
    public static BfFrame aiEnableSet(boolean enabled) {
        return ai(4).dataType(BfFlags.DATA_TYPE_U8).reqType(BfFlags.REQ_TYPE_SETTER)
                .data((byte) (enabled ? 1 : 0)).build();
    }

    /** App-initiated AI session end notification (cmd 5, REQ NONE -> ACK NONE). */
    public static BfFrame aiSessionEnd() {
        return ai(5).build();
    }
}
