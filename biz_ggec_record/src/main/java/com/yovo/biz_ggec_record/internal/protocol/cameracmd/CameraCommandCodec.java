package com.yovo.biz_ggec_record.internal.protocol.cameracmd;

import com.yovo.biz_ggec_record.internal.protocol.BfFlags;
import com.yovo.biz_ggec_record.internal.protocol.BfFrame;
import com.yovo.biz_ggec_record.internal.protocol.RecordCommandTable.Biz;

import java.nio.charset.StandardCharsets;

/** CAMERA (biz 6) command builders per AI pendant spec v1.01 §3.7. */
public final class CameraCommandCodec {

    private CameraCommandCodec() {
    }

    private static BfFrame.Builder cam(int cmd) {
        return BfFrame.build(Biz.CAMERA.index, cmd);
    }

    public static BfFrame snapParamsGet() {
        return cam(0).build();
    }

    public static BfFrame snapParamsSet(String json) {
        return cam(0).dataType(BfFlags.DATA_TYPE_JSON).reqType(BfFlags.REQ_TYPE_SETTER)
                .data(utf8(json)).build();
    }

    public static BfFrame videoParamsGet() {
        return cam(1).build();
    }

    public static BfFrame videoParamsSet(int durationSeconds) {
        String json = "{\"duration\":" + durationSeconds + "}";
        return cam(1).dataType(BfFlags.DATA_TYPE_JSON).reqType(BfFlags.REQ_TYPE_SETTER)
                .data(utf8(json)).build();
    }

    public static BfFrame snap(int count) {
        return cam(2).dataType(BfFlags.DATA_TYPE_U8).data((byte) count).build();
    }

    public static BfFrame scan() {
        return cam(3).build();
    }

    public static BfFrame live() {
        return cam(4).build();
    }

    public static BfFrame video(int durationSeconds) {
        return cam(5).dataType(BfFlags.DATA_TYPE_U8).data((byte) durationSeconds).build();
    }

    public static BfFrame stop() {
        return cam(6).build();
    }

    public static BfFrame thumb(String filename) {
        return cam(7).dataType(BfFlags.DATA_TYPE_PLAIN_TEXT).data(utf8(filename)).build();
    }

    public static BfFrame photo(String filename) {
        return cam(8).dataType(BfFlags.DATA_TYPE_PLAIN_TEXT).data(utf8(filename)).build();
    }

    public static BfFrame fileDelete(String filename) {
        return cam(9).dataType(BfFlags.DATA_TYPE_PLAIN_TEXT).data(utf8(filename)).build();
    }

    public static BfFrame empty() {
        return cam(10).build();
    }

    public static BfFrame avParamsGet() {
        return cam(11).build();
    }

    public static BfFrame avParamsSet(int audioRateKbps, double videoFps) {
        String json = "{\"audio_rate\":" + audioRateKbps + ",\"video_fps\":" + videoFps + "}";
        return avParamsSet(json);
    }

    public static BfFrame avParamsSet(String json) {
        return cam(11).dataType(BfFlags.DATA_TYPE_JSON).reqType(BfFlags.REQ_TYPE_SETTER)
                .data(utf8(json)).build();
    }

    public static BfFrame avStart() {
        return cam(12).build();
    }

    public static BfFrame avStatus() {
        return cam(13).build();
    }

    /** 获取直播状态（§3.7.15 CmdLiveStatus 14）。 */
    public static BfFrame liveStatus() {
        return cam(14).build();
    }

    private static byte[] utf8(String s) {
        return s == null ? new byte[0] : s.getBytes(StandardCharsets.UTF_8);
    }
}
