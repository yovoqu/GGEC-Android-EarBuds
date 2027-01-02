package com.yovo.biz_ggec_record.internal.download;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_ggec_record.provider.lib_common.log.RecordLog;
import com.yovo.lib_ggec_audio.record.AudioCodecProviderPort;
import com.yovo.lib_ggec_audio.record.AudioDecoder;
import com.yovo.lib_ggec_audio.record.AudioFileWriter;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 把设备下载得到的 {@code .opus}（Ogg 封装）逐包解码为同目录同名 {@code .pcm}。
 *
 * <p>设备录音文件是标准 Ogg Opus：第 1 个包为 {@code OpusHead}、第 2 个为 {@code OpusTags}，
 * 之后每个包即一帧 Opus 音频（16 kHz / 双声道 / 16-bit，与挂件媒体流一致）。这里按 Ogg 页的
 * lacing 值切包，丢掉前两个头包，再交给与音视频页同一个 {@link AudioDecoder} 解码落盘。</p>
 *
 * <p>失败不影响下载结果：只在日志里记录，原 {@code .opus} 保留可复查。</p>
 */
public final class OggOpusToPcmConverter {

    private static final String TAG = "OggOpusPcm";

    /** 与音视频页一致的输出格式。 */
    public static final int SAMPLE_RATE_HZ = 16_000;
    public static final int CHANNEL_COUNT = 2;

    private static final byte[] OGG_CAPTURE = {'O', 'g', 'g', 'S'};
    private static final int OGG_PAGE_HEADER_BYTES = 27;
    /** OpusHead + OpusTags 两个头包。 */
    private static final int OGG_HEADER_PACKETS = 2;

    private final AudioCodecProviderPort codecs;

    public OggOpusToPcmConverter(@NonNull AudioCodecProviderPort codecs) {
        this.codecs = codecs;
    }

    /** 是否为需要转码的 Opus 录音（按扩展名判断）。 */
    public static boolean isOpusName(@Nullable String name) {
        if (name == null) {
            return false;
        }
        String lower = name.toLowerCase(Locale.US);
        return lower.endsWith(".opus") || lower.endsWith(".ogg");
    }

    /**
     * 转码：{@code opusFile} → 同目录同名 {@code .pcm}。
     *
     * @return 生成的 PCM 文件；失败或不是 Ogg Opus 时返回 {@code null}
     */
    @Nullable
    public File convert(@NonNull File opusFile) {
        if (!opusFile.isFile() || opusFile.length() <= 0L) {
            return null;
        }
        byte[] raw;
        try {
            raw = readAllBytes(opusFile);
        } catch (IOException e) {
            RecordLog.w(TAG, "读取失败 " + opusFile.getAbsolutePath() + " : " + e.getMessage());
            return null;
        }
        if (!startsWithOgg(raw)) {
            RecordLog.w(TAG, "不是 Ogg 容器，跳过转码 " + opusFile.getName());
            return null;
        }
        List<byte[]> packets = extractPackets(raw);
        if (packets.size() <= OGG_HEADER_PACKETS) {
            RecordLog.w(TAG, "Ogg 包不足（" + packets.size() + "），跳过转码 " + opusFile.getName());
            return null;
        }

        File pcmFile = siblingPcm(opusFile);
        AudioDecoder decoder = null;
        AudioFileWriter writer = null;
        int ok = 0;
        int fail = 0;
        try {
            decoder = codecs.createDecoder();
            writer = codecs.createPcmFileWriter(pcmFile);
            for (int i = OGG_HEADER_PACKETS; i < packets.size(); i++) {
                byte[] pcm = decodePacket(decoder, packets.get(i));
                if (pcm == null || pcm.length == 0) {
                    fail++;
                    continue;
                }
                writer.writePcm(pcm);
                ok++;
            }
        } catch (RuntimeException e) {
            RecordLog.w(TAG, "转码异常 " + opusFile.getName() + " : " + e.getMessage());
        } finally {
            if (writer != null) {
                writer.close();
            }
            if (decoder != null) {
                decoder.release();
            }
        }
        if (ok == 0) {
            RecordLog.w(TAG, "转码失败（无有效包） " + opusFile.getName()
                    + " packets=" + (packets.size() - OGG_HEADER_PACKETS) + " fail=" + fail);
            // 没有内容就别留空文件。
            if (pcmFile.exists() && !pcmFile.delete()) {
                RecordLog.w(TAG, "清理空 PCM 失败 " + pcmFile.getAbsolutePath());
            }
            return null;
        }
        long durationMs = writer != null ? writer.getDurationMs() : 0L;
        RecordLog.i(TAG, "转码完成 " + pcmFile.getName()
                + " packets=" + (packets.size() - OGG_HEADER_PACKETS)
                + " ok=" + ok + " fail=" + fail
                + " bytes=" + pcmFile.length()
                + " durationMs=" + durationMs);
        return pcmFile;
    }

    /** 单包解码；失败时按音视频页的做法尝试按固定切片再解一次。 */
    @Nullable
    private static byte[] decodePacket(@NonNull AudioDecoder decoder, @NonNull byte[] packet) {
        byte[] pcm = decoder.decode(packet);
        if (pcm != null && pcm.length > 0) {
            return pcm;
        }
        for (int slice : new int[]{40, 80, 160}) {
            if (packet.length < slice || packet.length % slice != 0) {
                continue;
            }
            byte[] merged = new byte[0];
            boolean okAll = true;
            java.io.ByteArrayOutputStream out =
                    new java.io.ByteArrayOutputStream(packet.length / slice * 640);
            for (int offset = 0; offset < packet.length; offset += slice) {
                byte[] part = decoder.decode(
                        java.util.Arrays.copyOfRange(packet, offset, offset + slice));
                if (part == null || part.length == 0) {
                    okAll = false;
                    break;
                }
                out.write(part, 0, part.length);
            }
            if (okAll) {
                merged = out.toByteArray();
                if (merged.length > 0) {
                    return merged;
                }
            }
        }
        return null;
    }

    private static boolean startsWithOgg(@NonNull byte[] raw) {
        if (raw.length < OGG_CAPTURE.length) {
            return false;
        }
        for (int i = 0; i < OGG_CAPTURE.length; i++) {
            if (raw[i] != OGG_CAPTURE[i]) {
                return false;
            }
        }
        return true;
    }

    /**
     * 按 Ogg 页解析出所有包（含 OpusHead / OpusTags）。
     * lacing：段值 255 表示包继续，&lt;255 表示包在此结束。
     */
    @NonNull
    private static List<byte[]> extractPackets(@NonNull byte[] raw) {
        List<byte[]> packets = new ArrayList<>();
        java.io.ByteArrayOutputStream pending = new java.io.ByteArrayOutputStream();
        int offset = 0;
        while (offset + OGG_PAGE_HEADER_BYTES <= raw.length) {
            if (raw[offset] != OGG_CAPTURE[0] || raw[offset + 1] != OGG_CAPTURE[1]
                    || raw[offset + 2] != OGG_CAPTURE[2] || raw[offset + 3] != OGG_CAPTURE[3]) {
                break;
            }
            int segments = raw[offset + 26] & 0xFF;
            int segTable = offset + OGG_PAGE_HEADER_BYTES;
            if (segTable + segments > raw.length) {
                break;
            }
            int bodyStart = segTable + segments;
            int bodyLen = 0;
            for (int s = 0; s < segments; s++) {
                bodyLen += raw[segTable + s] & 0xFF;
            }
            if (bodyStart + bodyLen > raw.length) {
                break;
            }
            int bodyOffset = bodyStart;
            for (int s = 0; s < segments; s++) {
                int lace = raw[segTable + s] & 0xFF;
                pending.write(raw, bodyOffset, lace);
                bodyOffset += lace;
                if (lace < 255) {
                    packets.add(pending.toByteArray());
                    pending.reset();
                }
            }
            offset = bodyStart + bodyLen;
        }
        if (pending.size() > 0) {
            packets.add(pending.toByteArray());
        }
        return packets;
    }

    @NonNull
    private static byte[] readAllBytes(@NonNull File file) throws IOException {
        int initialSize = (int) Math.min(Math.max(file.length(), 4096L), 16L * 1024L * 1024L);
        ByteArrayOutputStream out = new ByteArrayOutputStream(initialSize);
        byte[] buf = new byte[8192];
        try (FileInputStream in = new FileInputStream(file)) {
            int n;
            while ((n = in.read(buf)) >= 0) {
                out.write(buf, 0, n);
            }
        }
        return out.toByteArray();
    }

    @NonNull
    private static File siblingPcm(@NonNull File opusFile) {
        String name = opusFile.getName();
        int dot = name.lastIndexOf('.');
        String base = dot > 0 ? name.substring(0, dot) : name;
        return new File(opusFile.getParentFile(), base + ".pcm");
    }
}
