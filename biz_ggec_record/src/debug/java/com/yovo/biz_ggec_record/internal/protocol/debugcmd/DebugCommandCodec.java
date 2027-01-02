package com.yovo.biz_ggec_record.internal.protocol.debugcmd;

import com.yovo.biz_ggec_record.internal.protocol.BfFlags;
import com.yovo.biz_ggec_record.internal.protocol.BfFrame;
import com.yovo.biz_ggec_record.internal.protocol.RecordCommandTable.Biz;

import java.nio.charset.StandardCharsets;

/** DEBUG (biz 4) command builders per CG01 spec v1.51 §3.5. Debug-variant only. */
public final class DebugCommandCodec {

    private DebugCommandCodec() {
    }

    private static BfFrame.Builder debug(int cmd) {
        return BfFrame.build(Biz.DEBUG.index, cmd);
    }

    public static BfFrame micDumpStart(String filename, int mode) {
        String safe = filename == null ? "" : filename.replace("\\", "\\\\").replace("\"", "\\\"");
        String json = "{\"filename\":\"" + safe + "\",\"mode\":" + mode + "}";
        return debug(0).dataType(BfFlags.DATA_TYPE_JSON).data(utf8(json)).build();
    }

    public static BfFrame micDumpStop(int mode) {
        return debug(1).dataType(BfFlags.DATA_TYPE_U8).data((byte) mode).build();
    }

    public static BfFrame moveFile(String filename) {
        return debug(2).dataType(BfFlags.DATA_TYPE_PLAIN_TEXT).data(utf8(filename)).build();
    }

    public static BfFrame factoryReset() {
        return debug(3).build();
    }

    public static BfFrame formatEmmc() {
        return debug(4).build();
    }

    public static BfFrame emmcLogGet() {
        return debug(5).build();
    }

    public static BfFrame emmcLogSet(boolean enable) {
        return debug(5).dataType(BfFlags.DATA_TYPE_U8).reqType(BfFlags.REQ_TYPE_SETTER)
                .data((byte) (enable ? 1 : 0)).build();
    }

    public static BfFrame cleanLog(String filename) {
        return debug(6).dataType(BfFlags.DATA_TYPE_PLAIN_TEXT).data(utf8(filename)).build();
    }

    public static BfFrame transferLog(String filename) {
        return debug(7).dataType(BfFlags.DATA_TYPE_PLAIN_TEXT).data(utf8(filename)).build();
    }

    public static BfFrame uplinkAlgo(String json) {
        return debug(8).dataType(BfFlags.DATA_TYPE_JSON).reqType(BfFlags.REQ_TYPE_SETTER)
                .data(utf8(json)).build();
    }

    public static BfFrame downlinkAlgo(String json) {
        return debug(9).dataType(BfFlags.DATA_TYPE_JSON).reqType(BfFlags.REQ_TYPE_SETTER)
                .data(utf8(json)).build();
    }

    public static BfFrame productionTest(String command) {
        return debug(10).dataType(BfFlags.DATA_TYPE_PLAIN_TEXT).reqType(BfFlags.REQ_TYPE_SETTER)
                .data(utf8(command)).build();
    }

    public static BfFrame getLogList() {
        return debug(11).build();
    }

    private static byte[] utf8(String s) {
        return s == null ? new byte[0] : s.getBytes(StandardCharsets.UTF_8);
    }
}
