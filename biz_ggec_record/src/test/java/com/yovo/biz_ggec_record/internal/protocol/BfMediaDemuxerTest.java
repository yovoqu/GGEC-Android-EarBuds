package com.yovo.biz_ggec_record.internal.protocol;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_ggec_record.internal.media.MediaFrame;
import com.yovo.biz_ggec_record.internal.protocol.devcmd.DevCommandCodec;

import org.junit.Test;

import java.util.Arrays;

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

    private static byte[] audioFrame(int seq, int opusLen) {
        return audioFrameWithDeclaredLen(seq, opusLen, 8 + opusLen);
    }

    private static byte[] audioFrameWithDeclaredLen(int seq, int opusLen, int declaredPayloadLen) {
        int realPayload = 8 + opusLen;
        byte[] frame = new byte[8 + realPayload];
        frame[0] = (byte) 0xFF;
        frame[1] = (byte) 0xFF;
        frame[2] = MediaFrame.TYPE_OPUS;
        frame[3] = (byte) seq;
        frame[6] = (byte) ((declaredPayloadLen >>> 8) & 0xFF);
        frame[7] = (byte) (declaredPayloadLen & 0xFF);
        return frame;
    }
}
