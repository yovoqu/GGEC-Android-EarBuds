package com.yovo.biz_ggec_record.internal.media;

import androidx.annotation.NonNull;

/**
 * 挂件 BLE 媒体帧协议（FF FF），与设备侧 CAP / .opusraw 对齐时以本文为准。
 *
 * <pre>
 * 公共 8 字节头（所有 type 相同）：
 *   [0-1] FF FF          同步字
 *   [2]   type           0x01=Opus 音频，0x02=JPEG 图片
 *   [3]   seq            本类型独立帧序：音频、图片各自独立计数器（u8 回绕），不可跨 type 比较
 *   [4]   id             音频固定 0；JPEG 为图片 id
 *   [5]   flags          0x00=DATA，0x01=START，0x02=END
 *   [6-7] len            u16 BE，公共头之后的 payload 字节数
 *
 * 音频 type=0x01（变长）：
 *   [0-7]   公共头
 *   [8-15]  ts_ms         u64 BE，采集时刻 epoch 毫秒（绝对时间戳）
 *   [16..]  Opus 数据    长度 = 帧头 [6-7] len（如 225），不含 8 字节 ts
 *   → payload（不含公共头）= ts_ms(8) + Opus(len) = len + 8（如 233）
 *   → 落盘 .opus / 送解码时只取 ts 后的 Opus 数据，不得包含时间戳
 *
 * 注意：
 *   旧固件也有把 len 写为整段 payload（ts+Opus=248）的；解析时兼容：
 *   len==248 → 按 248 取；否则按 len+8 取（含旧固件误填 240 → 248）。
 *
 * JPEG type=0x02（一张图 = START → DATA* → END；同一张图只有 START 带时间戳）：
 *   后续数据长度一律以公共头 [6-7] len（u16 BE）为准：整帧 = 8 + len。
 *   START flags=0x01  len=16  整帧 24B
 *     payload = total_len(u32 BE, 4) + ts_ms(u64 BE, 8，抓图 epoch 毫秒) + chunk_size(u32 BE, 4)
 *     chunk_size = 后续 DATA 每片载荷大小（当前 MEDIA_IMG_CHUNK = 240，0x000000F0）
 *   DATA  flags=0x00  len≤chunk_size 整帧=8+len
 *     payload = JPEG 分片（无时间戳）；本片字节数 = len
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

    /** JPEG START：total_len(4) + ts_ms(8) + chunk_size(4)。 */
    public static final int JPEG_START_PAYLOAD_BYTES = 16;
    /** JPEG START 中 chunk_size 字段长度。 */
    public static final int JPEG_CHUNK_SIZE_BYTES = 4;
    /** JPEG START 中 total_len 字段长度。 */
    public static final int JPEG_TOTAL_LEN_BYTES = 4;
    /** JPEG START 中 ts_ms 字段长度（仅 START 携带）。 */
    public static final int JPEG_TS_BYTES = 8;
    /** JPEG DATA 每片 payload 的默认上限 / chunk_size 缺省值。 */
    public static final int JPEG_DATA_PAYLOAD_MAX_BYTES = 240;
    /** JPEG END：crc32(4)。 */
    public static final int JPEG_END_PAYLOAD_BYTES = 4;

    private PendantMediaProtocol() {
    }

    /**
     * 由帧头 [6-7] 声明长度得到实际应读取的 payload 长度。
     * <ul>
     *   <li>音频：len 是 Opus 数据长度（不含 8 字节 ts，如 225）→ payload = len + 8</li>
     *   <li>音频旧固件：len 直接写整段 payload（ts+Opus=248）→ 原样</li>
     *   <li>图片及其它：原样返回 declaredLen（START/DATA/END 变长都靠帧头 len）</li>
     * </ul>
     */
    public static int resolvePayloadLen(int type, int declaredLen) {
        if (type == TYPE_OPUS) {
            if (declaredLen == OPUS_PAYLOAD_BYTES) {
                return OPUS_PAYLOAD_BYTES;
            }
            return declaredLen + OPUS_TS_BYTES;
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
