package com.yovo.biz_ggec_cg.internal.center.protocol.customcmd;

import com.yovo.biz_ggec_cg.internal.center.protocol.BfFlags;
import com.yovo.biz_ggec_cg.internal.center.protocol.BfFrame;
import com.yovo.biz_ggec_cg.internal.center.protocol.CgCommandTable.Biz;

import java.nio.charset.StandardCharsets;

/** CUSTOM (biz 5) command builders per CG01 spec v1.51 §3.6. */
public final class CustomCommandCodec {

    private CustomCommandCodec() {
    }

    private static BfFrame.Builder custom(int cmd) {
        return BfFrame.build(Biz.CUSTOM.index, cmd);
    }

    public static BfFrame recordStart() {
        return custom(0).build();
    }

    public static BfFrame recordStop() {
        return custom(1).build();
    }

    public static BfFrame recordStatus() {
        return custom(2).build();
    }

    public static BfFrame getAudioList() {
        return custom(3).build();
    }

    public static BfFrame getAudio(String filename) {
        return custom(4).dataType(BfFlags.DATA_TYPE_PLAIN_TEXT)
                .data(utf8(filename)).build();
    }

    public static BfFrame audioFileDelete(String filename) {
        return custom(5).dataType(BfFlags.DATA_TYPE_PLAIN_TEXT)
                .data(utf8(filename)).build();
    }

    public static BfFrame keySettings(String json) {
        return custom(6).dataType(BfFlags.DATA_TYPE_JSON).reqType(BfFlags.REQ_TYPE_SETTER)
                .data(utf8(json)).build();
    }

    public static BfFrame keyGettings() {
        return custom(7).build();
    }

    public static BfFrame translationState(int state) {
        return custom(8).dataType(BfFlags.DATA_TYPE_U8).reqType(BfFlags.REQ_TYPE_SETTER)
                .data((byte) state).build();
    }

    public static BfFrame musicControl(int action) {
        return custom(9).dataType(BfFlags.DATA_TYPE_U8).reqType(BfFlags.REQ_TYPE_SETTER)
                .data((byte) action).build();
    }

    public static BfFrame cancelTrans() {
        return custom(10).build();
    }

    public static BfFrame getAudioCount() {
        return custom(11).build();
    }

    public static BfFrame reconnect(int enable) {
        return custom(12).dataType(BfFlags.DATA_TYPE_U8).reqType(BfFlags.REQ_TYPE_SETTER)
                .data((byte) enable).build();
    }

    private static byte[] utf8(String s) {
        return s == null ? new byte[0] : s.getBytes(StandardCharsets.UTF_8);
    }
}
