package com.yovo.biz_ggec_record.internal.protocol;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_ggec_record.internal.media.MediaFrame;
import com.yovo.biz_ggec_record.internal.media.PendantMediaProtocol;
import com.yovo.biz_ggec_record.internal.protocol.devcmd.DevCommandCodec;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class BfMediaDemuxerTest {

    @Test
    public void splitsMixedBfAndMediaOnSameStream() {
        byte[] bf = BfCodec.encode(DevCommandCodec.info());
        byte[] media = audioFrame(7, 240);
        byte[] mixed = new byte[bf.length + media.length];
        System.arraycopy(bf, 0, mixed, 0, bf.length);
        System.arraycopy(media, 0, mixed, bf.length, media.length);

        BfMediaDemuxer demuxer = new BfMediaDemuxer();
        BfMediaDemuxer.Slice slice = demuxer.feed(mixed);
        assertEquals(1, slice.bfFrames.size());
        assertEquals(1, slice.mediaFrames.size());
        assertTrue(Arrays.equals(bf, slice.bfFrames.get(0)));
        assertEquals(MediaFrame.TYPE_OPUS, slice.mediaFrames.get(0).type);
        assertEquals(7, slice.mediaFrames.get(0).seq);
        assertEquals(248, slice.mediaFrames.get(0).payload.length);
    }

    @Test
    public void reassemblesSplitMediaAcrossChunks() {
        byte[] media = audioFrame(1, 240);
        byte[] first = Arrays.copyOf(media, 40);
        byte[] rest = Arrays.copyOfRange(media, 40, media.length);
        BfMediaDemuxer demuxer = new BfMediaDemuxer();
        assertEquals(0, demuxer.feed(first).mediaFrames.size());
        BfMediaDemuxer.Slice slice = demuxer.feed(rest);
        assertEquals(1, slice.mediaFrames.size());
        assertEquals(0, slice.bfFrames.size());
    }

    /** 固件 len 误填 240 时仍按协议取满 ts+Opus=248。 */
    @Test
    public void correctsOpusLenWhenFirmwareDeclares240() {
        byte[] media = audioFrameWithDeclaredLen(9, 240, 240);
        BfMediaDemuxer.Slice slice = new BfMediaDemuxer().feed(media);
        assertEquals(1, slice.mediaFrames.size());
        assertEquals(248, slice.mediaFrames.get(0).payload.length);
    }

    /** 现固件 audio len 只算 Opus 数据长度（不含 8 字节 ts）：225 → payload 233。 */
    @Test
    public void opusLenFieldExcludesTimestamp() {
        byte[] media = audioFrameWithDeclaredLen(10, 225, 225);
        BfMediaDemuxer.Slice slice = new BfMediaDemuxer().feed(media);
        assertEquals(1, slice.mediaFrames.size());
        assertEquals(8 + 225, slice.mediaFrames.get(0).payload.length);
    }

    /**
     * BES 248B BLE notify 截断 32kbps Opus 帧（声明 len=0x00F0 -> 整帧 256B，实际每 notify 248B）：
     * 必须通过 chunk 边界前瞻保护实现 100% 恢复（0 丢帧），含 u8 seq 回绕与 flushPending 末尾帧。
     */
    @Test
    public void recovers100PercentOfTruncated248ByteOpusFramesAndFlushPending() {
        BfMediaDemuxer demuxer = new BfMediaDemuxer();
        List<MediaFrame> recovered = new ArrayList<>();
        int[] seqs = {253, 254, 255, 0, 1, 2, 3, 4, 5, 6};

        for (int i = 0; i < seqs.length; i++) {
            byte[] full256 = audioFrameWithPattern(seqs[i], 240, 240, (byte) (0x20 + i));
            byte[] truncated248 = Arrays.copyOf(full256, 248);
            BfMediaDemuxer.Slice slice = demuxer.feed(truncated248);
            assertEquals(0, slice.bfFrames.size());
            recovered.addAll(slice.mediaFrames);
        }
        // 前 9 帧由后续 chunk 边界触发吐出，第 10 帧留在缓冲中等待 flushPending()
        assertEquals(seqs.length - 1, recovered.size());
        assertEquals(248, demuxer.bufferedSize());

        List<MediaFrame> flushed = demuxer.flushPending();
        assertEquals(1, flushed.size());
        assertEquals(0, demuxer.bufferedSize());
        assertTrue(demuxer.flushPending().isEmpty());
        recovered.addAll(flushed);

        assertEquals(seqs.length, recovered.size());
        for (int i = 0; i < seqs.length; i++) {
            MediaFrame frame = recovered.get(i);
            assertEquals(MediaFrame.TYPE_OPUS, frame.type);
            assertEquals(seqs[i], frame.seq);
            assertEquals(240, frame.payload.length); // 8B ts + 232B Opus
            assertEquals((byte) (0x20 + i), frame.payload[8]);
            assertEquals((byte) (0x20 + i), frame.payload[239]);
        }
    }

    /** 248B 截断 Opus 后紧跟 BF 控制帧时，必须分别完整吐出截断 Opus 与 BF 帧。 */
    @Test
    public void recoversTruncatedOpusFollowedByValidBfFrame() {
        BfMediaDemuxer demuxer = new BfMediaDemuxer();
        byte[] truncated248 = Arrays.copyOf(audioFrameWithPattern(12, 240, 240, (byte) 0x5A), 248);
        byte[] bf = BfCodec.encode(DevCommandCodec.info());

        assertEquals(0, demuxer.feed(truncated248).mediaFrames.size());
        BfMediaDemuxer.Slice slice = demuxer.feed(bf);

        assertEquals(1, slice.mediaFrames.size());
        assertEquals(12, slice.mediaFrames.get(0).seq);
        assertEquals(240, slice.mediaFrames.get(0).payload.length);
        assertEquals(1, slice.bfFrames.size());
        assertArrayEquals(bf, slice.bfFrames.get(0));
        assertEquals(0, demuxer.bufferedSize());
    }

    /** 248B 截断 Opus 后紧跟 JPEG START/DATA/END 时，不吞 JPEG 帧头。 */
    @Test
    public void recoversTruncatedOpusFollowedByJpegFrames() {
        BfMediaDemuxer demuxer = new BfMediaDemuxer();
        byte[] truncated248 = Arrays.copyOf(audioFrameWithPattern(5, 240, 240, (byte) 0x33), 248);
        byte[] jpegStart = jpegFrame(0, 1, MediaFrame.FLAG_START, new byte[PendantMediaProtocol.JPEG_START_PAYLOAD_BYTES]);
        byte[] jpegData = jpegFrame(1, 1, MediaFrame.FLAG_DATA, new byte[64]);
        byte[] jpegEnd = jpegFrame(2, 1, MediaFrame.FLAG_END, new byte[PendantMediaProtocol.JPEG_END_PAYLOAD_BYTES]);

        assertEquals(0, demuxer.feed(truncated248).mediaFrames.size());

        BfMediaDemuxer.Slice s1 = demuxer.feed(jpegStart);
        assertEquals(2, s1.mediaFrames.size());
        assertEquals(MediaFrame.TYPE_OPUS, s1.mediaFrames.get(0).type);
        assertEquals(5, s1.mediaFrames.get(0).seq);
        assertEquals(240, s1.mediaFrames.get(0).payload.length);
        assertEquals(MediaFrame.TYPE_JPEG, s1.mediaFrames.get(1).type);
        assertEquals(MediaFrame.FLAG_START, s1.mediaFrames.get(1).flags);

        BfMediaDemuxer.Slice s2 = demuxer.feed(jpegData);
        assertEquals(1, s2.mediaFrames.size());
        assertEquals(MediaFrame.FLAG_DATA, s2.mediaFrames.get(0).flags);
        assertEquals(64, s2.mediaFrames.get(0).payload.length);

        BfMediaDemuxer.Slice s3 = demuxer.feed(jpegEnd);
        assertEquals(1, s3.mediaFrames.size());
        assertEquals(MediaFrame.FLAG_END, s3.mediaFrames.get(0).flags);
    }

    /** 真实的 248B + 8B 跨包续传绝不被误判为截断，必须拼出完整 248B payload。 */
    @Test
    public void preservesGenuine248Plus8ContinuationChunk() {
        byte[] full256 = audioFrameWithPattern(21, 240, 240, (byte) 0x77);
        full256[248] = 0x11;
        full256[255] = 0x7F;
        byte[] part1 = Arrays.copyOfRange(full256, 0, 248);
        byte[] part2 = Arrays.copyOfRange(full256, 248, 256);

        BfMediaDemuxer demuxer = new BfMediaDemuxer();
        assertEquals(0, demuxer.feed(part1).mediaFrames.size());

        BfMediaDemuxer.Slice slice = demuxer.feed(part2);
        assertEquals(1, slice.mediaFrames.size());
        MediaFrame frame = slice.mediaFrames.get(0);
        assertEquals(21, frame.seq);
        assertEquals(248, frame.payload.length);
        assertArrayEquals(Arrays.copyOfRange(full256, 8, 256), frame.payload);
        assertEquals(0, demuxer.bufferedSize());
    }

    /** 真实 20B MTU 分片传输仍可完整重组。 */
    @Test
    public void preservesGenuine20ByteMtuFragmentedFrames() {
        byte[] full256 = audioFrameWithPattern(42, 240, 240, (byte) 0x44);
        BfMediaDemuxer demuxer = new BfMediaDemuxer();
        List<MediaFrame> out = new ArrayList<>();
        for (int off = 0; off < full256.length; off += 20) {
            int end = Math.min(full256.length, off + 20);
            out.addAll(demuxer.feed(Arrays.copyOfRange(full256, off, end)).mediaFrames);
        }
        assertEquals(1, out.size());
        assertEquals(42, out.get(0).seq);
        assertEquals(248, out.get(0).payload.length);
        assertArrayEquals(Arrays.copyOfRange(full256, 8, 256), out.get(0).payload);
        assertEquals(0, demuxer.bufferedSize());
    }

    private static byte[] audioFrame(int seq, int opusLen) {
        return audioFrameWithDeclaredLen(seq, opusLen, 8 + opusLen);
    }

    private static byte[] audioFrameWithDeclaredLen(int seq, int opusLen, int declaredPayloadLen) {
        return audioFrameWithPattern(seq, opusLen, declaredPayloadLen, (byte) 0x00);
    }

    private static byte[] audioFrameWithPattern(int seq, int opusLen, int declaredPayloadLen, byte fill) {
        int realPayload = 8 + opusLen;
        byte[] frame = new byte[8 + realPayload];
        frame[0] = (byte) 0xFF;
        frame[1] = (byte) 0xFF;
        frame[2] = MediaFrame.TYPE_OPUS;
        frame[3] = (byte) seq;
        frame[4] = 0;
        frame[5] = MediaFrame.FLAG_DATA;
        frame[6] = (byte) ((declaredPayloadLen >>> 8) & 0xFF);
        frame[7] = (byte) (declaredPayloadLen & 0xFF);
        Arrays.fill(frame, 16, frame.length, fill);
        return frame;
    }

    private static byte[] jpegFrame(int seq, int id, int flags, byte[] payload) {
        byte[] frame = new byte[8 + payload.length];
        frame[0] = (byte) 0xFF;
        frame[1] = (byte) 0xFF;
        frame[2] = MediaFrame.TYPE_JPEG;
        frame[3] = (byte) seq;
        frame[4] = (byte) id;
        frame[5] = (byte) flags;
        frame[6] = (byte) ((payload.length >>> 8) & 0xFF);
        frame[7] = (byte) (payload.length & 0xFF);
        System.arraycopy(payload, 0, frame, 8, payload.length);
        return frame;
    }
}
