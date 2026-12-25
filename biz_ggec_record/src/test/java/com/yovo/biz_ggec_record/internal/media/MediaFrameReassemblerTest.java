package com.yovo.biz_ggec_record.internal.media;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import org.junit.Test;

import java.util.Arrays;
import java.util.zip.CRC32;

public class MediaFrameReassemblerTest {

    @Test
    public void splitsStickyAudioFrame() {
        byte[] frame = audioFrame(3, 240);
        byte[] first = Arrays.copyOf(frame, 100);
        byte[] rest = Arrays.copyOfRange(frame, 100, frame.length);
        MediaFrameReassembler assembler = new MediaFrameReassembler();
        assertEquals(0, assembler.feed(first).size());
        var frames = assembler.feed(rest);
        assertEquals(1, frames.size());
        assertEquals(MediaFrame.TYPE_OPUS, frames.get(0).type);
        assertEquals(3, frames.get(0).seq);
        assertEquals(248, frames.get(0).payload.length);
        assertEquals(240, frames.get(0).payload.length - 8);
    }

    @Test
    public void assemblesJpegAndChecksCrc() {
        byte[] jpeg = new byte[] {1, 2, 3, 4, 5};
        CRC32 crc32 = new CRC32();
        crc32.update(jpeg);
        int crc = (int) crc32.getValue();
        JpegAssembler assembler = new JpegAssembler();
        assertNull(assembler.feed(jpegFrame(MediaFrame.FLAG_START, startPayload(jpeg.length, 99L))));
        assertNull(assembler.feed(jpegFrame(MediaFrame.FLAG_DATA, jpeg)));
        JpegAssembler.JpegImage image = assembler.feed(jpegFrame(MediaFrame.FLAG_END, intBytes(crc)));
        assertNotNull(image);
        assertEquals(99L, image.timestampMs());
        assertEquals(5, image.jpeg().length);
    }

    private static MediaFrame jpegFrame(int flags, byte[] payload) {
        return new MediaFrame(MediaFrame.TYPE_JPEG, 1, 0, flags, payload);
    }

    private static byte[] startPayload(int total, long ts) {
        byte[] payload = new byte[PendantMediaProtocol.JPEG_START_PAYLOAD_BYTES];
        System.arraycopy(intBytes(total), 0, payload, 0, 4);
        for (int i = 7; i >= 0; i--) {
            payload[4 + (7 - i)] = (byte) ((ts >> (i * 8)) & 0xFF);
        }
        System.arraycopy(intBytes(PendantMediaProtocol.JPEG_DATA_PAYLOAD_MAX_BYTES), 0, payload, 12, 4);
        return payload;
    }

    private static byte[] intBytes(int value) {
        return new byte[] {
                (byte) ((value >>> 24) & 0xFF),
                (byte) ((value >>> 16) & 0xFF),
                (byte) ((value >>> 8) & 0xFF),
                (byte) (value & 0xFF)
        };
    }

    private static byte[] audioFrame(int seq, int opusLen) {
        int payload = 8 + opusLen;
        byte[] frame = new byte[8 + payload];
        frame[0] = (byte) 0xFF;
        frame[1] = (byte) 0xFF;
        frame[2] = MediaFrame.TYPE_OPUS;
        frame[3] = (byte) seq;
        frame[6] = (byte) ((payload >>> 8) & 0xFF);
        frame[7] = (byte) (payload & 0xFF);
        return frame;
    }
}
