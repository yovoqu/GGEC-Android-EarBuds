package com.yovo.biz_ggec_record.internal.protocol.otacmd;

import com.yovo.biz_ggec_record.internal.protocol.BfFlags;
import com.yovo.biz_ggec_record.internal.protocol.BfFrame;
import com.yovo.biz_ggec_record.internal.protocol.RecordCommandTable.Biz;

import java.nio.charset.StandardCharsets;

/** OTA (biz 2) BLE control command builders per CG01 spec v1.51 §3.3. */
public final class OtaCommandCodec {

    private OtaCommandCodec() {
    }

    private static BfFrame.Builder ota(int cmd) {
        return BfFrame.build(Biz.OTA.index, cmd);
    }

    /** @param mode 0=镜像升级(系统升级)，1=应用升级 (§3.3.1 新协议 U8)。 */
    public static BfFrame start(int mode) {
        return ota(0).dataType(BfFlags.DATA_TYPE_U8).data((byte) mode).build();
    }

    /** 兼容旧调用：默认 0(镜像/系统升级)。 */
    public static BfFrame start() {
        return start(0);
    }

    public static BfFrame stop(int reason) {
        return ota(1).dataType(BfFlags.DATA_TYPE_U8).data((byte) reason).build();
    }

    public static BfFrame fileStart(String filename) {
        byte[] bytes = filename == null ? new byte[0] : filename.getBytes(StandardCharsets.UTF_8);
        return ota(2).dataType(BfFlags.DATA_TYPE_PLAIN_TEXT).data(bytes).build();
    }

    public static BfFrame progress(long bytesTransferred) {
        return ota(3).dataType(BfFlags.DATA_TYPE_U32).data(u32(bytesTransferred)).build();
    }

    public static BfFrame fileCancel() {
        return ota(4).build();
    }

    public static BfFrame fileStop(long crc32) {
        return ota(5).dataType(BfFlags.DATA_TYPE_U32).data(u32(crc32)).build();
    }

    private static byte[] u32(long v) {
        return new byte[]{
                (byte) ((v >>> 24) & 0xFF),
                (byte) ((v >>> 16) & 0xFF),
                (byte) ((v >>> 8) & 0xFF),
                (byte) (v & 0xFF)
        };
    }
}
