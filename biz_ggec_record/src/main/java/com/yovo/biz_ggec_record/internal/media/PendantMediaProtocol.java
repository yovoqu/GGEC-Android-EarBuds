package com.yovo.biz_ggec_record.internal.media;

import androidx.annotation.NonNull;

/**
 * 挂件 BLE 媒体帧协议（FF FF），与设备侧 CAP / .opusraw 对齐时以本文为准。
 *
 * <pre>
 * 公共 8 字节头（所有 type 相同）：
 *   [0-1] FF FF          同步字
 *   [2]   type           0x01=Opus 音频，0x02=JPEG 图片
 *   [3]   seq            音视频混流公共帧序（Opus/JPEG 共用；缺帧按该序号跨 type 统计）
 *   [4]   id             音频固定 0；JPEG 为图片 id
 *   [5]   flags          0x00=DATA，0x01=START，0x02=END
 *   [6-7] len            u16 BE，公共头之后的 payload 字节数
 *
 * 音频 type=0x01（整帧固定 256 字节）：
 *   [0-7]   公共头
 *   [8-15]  ts_ms         u64 BE，采集时刻 epoch 毫秒（绝对时间戳）
 *   [16-255] Opus 数据    固定 240 字节
 *   → payload（不含公共头）= ts_ms(8) + Opus(240) = 248
 *   → 落盘 .opus / 送解码时只取后 240 字节，不得包含时间戳
 *
 * 注意：
 *   部分固件把 len 误填为 240（只写了 Opus 长度），拆帧时仍按 248 取满，
 *   否则会把 ts 当成 Opus 头、并丢掉真正 Opus 的末尾 8 字节。
 *
 * JPEG type=0x02（一张图 = START → DATA* → END；同一张图只有 START 带时间戳）：
 *   后续数据长度一律以公共头 [6-7] len（u16 BE）为准：整帧 = 8 + len。
 *   START flags=0x01  len=12  整帧 20B
 *     payload = total_len(u32 BE, 4) + ts_ms(u64 BE, 8，抓图 epoch 毫秒)
 *   DATA  flags=0x00  len≤240 整帧=8+len（≤248B）
 *     payload = JPEG 分片（无时间戳）；本片字节数 = len，不是固定 240
 *   END   flags=0x02  len=4   整帧 12B
 *     payload = crc32(u32 BE, 4)，校验范围为拼接后的 JPEG 本体
 *
 * 拆帧规则：
 *   - 音频：协议固定 payload=248；固件若 len 误填 240 仍按 248 取（见 resolvePayloadLen）
 *   - 图片：严格按帧头 [6-7] len 取 payload，不做长度纠正
 * </pre>
 *
 * @see MediaFrame
 * @see JpegAssembler
 * @see com.yovo.biz_ggec_record.internal.protocol.BfMediaDemuxer
 * @see MediaFrameReassembler
 * @see PendantMediaRecorder
 */
public final class PendantMediaProtocol {

    /** 同步字高字节 / 低字节均为 0xFF。 */
    public static final int SYNC_BYTE = 0xFF;

    /** 公共帧头长度（含 sync/type/seq/id/flags/len）。 */
    public static final int COMMON_HEADER_BYTES = 8;

    /** type：Opus 音频。 */
    public static final int TYPE_OPUS = 0x01;
    /** type：JPEG 图片。 */
    public static final int TYPE_JPEG = 0x02;

    /** flags：中间数据。 */
    public static final int FLAG_DATA = 0x00;
    /** flags：分片开始。 */
    public static final int FLAG_START = 0x01;
    /** flags：分片结束。 */
    public static final int FLAG_END = 0x02;

    /** 音频时间戳 ts_ms 长度（公共头之后）。 */
    public static final int OPUS_TS_BYTES = 8;
    /** 单帧 Opus 载荷长度（不含时间戳）。 */
    public static final int OPUS_PACKET_BYTES = 240;
    /** 音频 payload = ts_ms + Opus。 */
    public static final int OPUS_PAYLOAD_BYTES = OPUS_TS_BYTES + OPUS_PACKET_BYTES;
    /** 音频整帧 = 公共头 + payload。 */
    public static final int OPUS_FRAME_BYTES = COMMON_HEADER_BYTES + OPUS_PAYLOAD_BYTES;

    /** JPEG START：total_len(4) + ts_ms(8)。 */
    public static final int JPEG_START_PAYLOAD_BYTES = 12;
    /** JPEG START 中 total_len 字段长度。 */
    public static final int JPEG_TOTAL_LEN_BYTES = 4;
    /** JPEG START 中 ts_ms 字段长度（仅 START 携带）。 */
    public static final int JPEG_TS_BYTES = 8;
    /** JPEG DATA 单片 payload 上限。 */
    public static final int JPEG_DATA_PAYLOAD_MAX_BYTES = 240;
    /** JPEG END：crc32(4)。 */
    public static final int JPEG_END_PAYLOAD_BYTES = 4;

    private PendantMediaProtocol() {
    }

    /**
     * 由帧头 [6-7] 声明长度得到实际应读取的 payload 长度。
     * <ul>
     *   <li>音频：协议固定 {@link #OPUS_PAYLOAD_BYTES}；兼容固件把 len 误填成 240</li>
     *   <li>图片及其它：原样返回 declaredLen（START/DATA/END 变长都靠帧头 len）</li>
     * </ul>
     */
    public static int resolvePayloadLen(int type, int declaredLen) {
        if (type == TYPE_OPUS
                && (declaredLen == OPUS_PACKET_BYTES || declaredLen == OPUS_PAYLOAD_BYTES)) {
            return OPUS_PAYLOAD_BYTES;
        }
        return declaredLen;
    }

    /** flags → start / data / end，便于日志对照图片流状态机。 */
    @NonNull
    public static String flagsName(int flags) {
        if (flags == FLAG_START) {
            return "start";
        }
        if (flags == FLAG_END) {
            return "end";
        }
        if (flags == FLAG_DATA) {
            return "data";
        }
        return "flags=0x" + Integer.toHexString(flags & 0xFF);
    }
}
