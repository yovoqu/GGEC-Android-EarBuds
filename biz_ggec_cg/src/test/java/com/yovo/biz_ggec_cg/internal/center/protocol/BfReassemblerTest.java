package com.yovo.biz_ggec_cg.internal.center.protocol;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_ggec_cg.internal.center.protocol.devcmd.DevCommandCodec;

import org.junit.Test;

import java.util.List;

public class BfReassemblerTest {

    private static byte[] cat(byte[] a, byte[] b) {
        byte[] r = new byte[a.length + b.length];
        System.arraycopy(a, 0, r, 0, a.length);
        System.arraycopy(b, 0, r, a.length, b.length);
        return r;
    }

    @Test
    public void splitFrameIsReassembled() {
        byte[] frame = BfCodec.encode(DevCommandCodec.info());
        BfStreamReassembler r = new BfStreamReassembler();
        assertTrue(r.feed(new byte[]{frame[0], frame[1], frame[2]}).isEmpty());
        List<byte[]> out = r.feed(java.util.Arrays.copyOfRange(frame, 3, frame.length));
        assertEquals(1, out.size());
        assertArrayEquals(frame, out.get(0));
    }

    @Test
    public void twoFramesInOneChunk() {
        byte[] f1 = BfCodec.encode(DevCommandCodec.info());
        byte[] f2 = BfCodec.encode(DevCommandCodec.timeGet());
        BfStreamReassembler r = new BfStreamReassembler();
        List<byte[]> out = r.feed(cat(f1, f2));
        assertEquals(2, out.size());
        assertArrayEquals(f1, out.get(0));
        assertArrayEquals(f2, out.get(1));
    }

    @Test
    public void garbagePrefixResyncs() {
        byte[] frame = BfCodec.encode(DevCommandCodec.info());
        BfStreamReassembler r = new BfStreamReassembler();
        List<byte[]> out = r.feed(cat(new byte[]{0x00, 0x11, 0x22}, frame));
        assertEquals(1, out.size());
        assertArrayEquals(frame, out.get(0));
    }

    @Test
    public void bigDataAssemblesToTotalSize() {
        BfBigDataAssembler a = new BfBigDataAssembler();
        a.prepare(4, 8);
        assertNull(a.feed(new byte[]{1, 2, 3, 4}));
        byte[] full = a.feed(new byte[]{5, 6, 7, 8});
        assertArrayEquals(new byte[]{1, 2, 3, 4, 5, 6, 7, 8}, full);
    }

    @Test
    public void bigDataStripsTwelveByteHeader() {
        BfBigDataAssembler a = new BfBigDataAssembler();
        a.prepare(4, 8);
        byte[] chunk1 = new byte[12 + 4];
        chunk1[0] = 0x42;
        chunk1[1] = 0x46;
        chunk1[12] = 1;
        chunk1[13] = 2;
        chunk1[14] = 3;
        chunk1[15] = 4;
        assertNull(a.feed(chunk1));
        byte[] full = a.feed(new byte[]{5, 6, 7, 8});
        assertArrayEquals(new byte[]{1, 2, 3, 4, 5, 6, 7, 8}, full);
    }
}
