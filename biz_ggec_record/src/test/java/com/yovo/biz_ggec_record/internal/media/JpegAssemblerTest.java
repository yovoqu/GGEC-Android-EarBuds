package com.yovo.biz_ggec_record.internal.media;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.zip.CRC32;

public class JpegAssemblerTest {

    @Test
    public void assemblesJpegAndChecksCrc() {
        byte[] jpeg = new byte[] {1, 2, 3, 4, 5};
        int crc = crc32(jpeg);
        JpegAssembler assembler = new JpegAssembler();
        assertNull(assembler.feed(jpegFrame(0, 0, MediaFrame.FLAG_START, startPayload(jpeg.length, 99L, 240))));
        assertNull(assembler.feed(jpegFrame(1, 0, MediaFrame.FLAG_DATA, jpeg)));
        JpegAssembler.JpegImage image = assembler.feed(jpegFrame(2, 0, MediaFrame.FLAG_END, intBytes(crc)));
        assertNotNull(image);
        assertTrue(image.crcOk());
        assertEquals(99L, image.timestampMs());
        assertArrayEquals(jpeg, image.jpeg());
    }

    @Test
    public void dropsMismatchedImageIdFramesWithoutCorruptingActiveImage() {
        byte[] part1 = new byte[] {10, 20, 30, 40, 50};
        byte[] part2 = new byte[] {60, 70, 80, 90, 100};
        byte[] expected = new byte[] {10, 20, 30, 40, 50, 60, 70, 80, 90, 100};
        byte[] rogue = new byte[] {99, 99, 99, 99, 99};

        JpegAssembler assembler = new JpegAssembler();
        assertNull(assembler.feed(jpegFrame(0, 1, MediaFrame.FLAG_START, startPayload(expected.length, 1234L, 5))));
        assertNull(assembler.feed(jpegFrame(1, 1, MediaFrame.FLAG_DATA, part1)));
        // 混入旧图/错图 id=2 的 DATA 与 END 必须直接丢弃，不得写入当前图片缓冲或中止组装
        assertNull(assembler.feed(jpegFrame(9, 2, MediaFrame.FLAG_DATA, rogue)));
        assertNull(assembler.feed(jpegFrame(10, 2, MediaFrame.FLAG_END, intBytes(crc32(rogue)))));
        assertNull(assembler.feed(jpegFrame(2, 1, MediaFrame.FLAG_DATA, part2)));

        JpegAssembler.JpegImage image = assembler.feed(
                jpegFrame(3, 1, MediaFrame.FLAG_END, intBytes(crc32(expected))));
        assertNotNull(image);
        assertTrue(image.crcOk());
        assertEquals(1234L, image.timestampMs());
        assertArrayEquals(expected, image.jpeg());
        assertTrue(assembler.summary().contains("dataIdMismatch=2"));
    }

    @Test
    public void reusesCrc32CleanlyAcrossConsecutiveImages() {
        byte[] img1 = new byte[] {1, 3, 5, 7};
        byte[] img2 = new byte[] {2, 4, 6, 8, 10, 12};
        JpegAssembler assembler = new JpegAssembler();

        assertNull(assembler.feed(jpegFrame(0, 1, MediaFrame.FLAG_START, startPayload(img1.length, 100L, 240))));
        assertNull(assembler.feed(jpegFrame(1, 1, MediaFrame.FLAG_DATA, img1)));
        JpegAssembler.JpegImage out1 = assembler.feed(jpegFrame(2, 1, MediaFrame.FLAG_END, intBytes(crc32(img1))));
        assertNotNull(out1);
        assertTrue(out1.crcOk());
        assertArrayEquals(img1, out1.jpeg());

        assertNull(assembler.feed(jpegFrame(0, 2, MediaFrame.FLAG_START, startPayload(img2.length, 200L, 240))));
        assertNull(assembler.feed(jpegFrame(1, 2, MediaFrame.FLAG_DATA, img2)));
        JpegAssembler.JpegImage out2 = assembler.feed(jpegFrame(2, 2, MediaFrame.FLAG_END, intBytes(crc32(img2))));
        assertNotNull(out2);
        assertTrue(out2.crcOk());
        assertArrayEquals(img2, out2.jpeg());
    }

    private static int crc32(byte[] data) {
        CRC32 crc = new CRC32();
        crc.update(data);
        return (int) crc.getValue();
    }

    private static MediaFrame jpegFrame(int seq, int id, int flags, byte[] payload) {
        return new MediaFrame(MediaFrame.TYPE_JPEG, seq, id, flags, payload);
    }

    private static byte[] startPayload(int total, long ts, int chunkSize) {
        byte[] payload = new byte[PendantMediaProtocol.JPEG_START_PAYLOAD_BYTES];
        System.arraycopy(intBytes(total), 0, payload, 0, 4);
        for (int i = 7; i >= 0; i--) {
            payload[4 + (7 - i)] = (byte) ((ts >> (i * 8)) & 0xFF);
        }
        System.arraycopy(intBytes(chunkSize), 0, payload, 12, 4);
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
}
