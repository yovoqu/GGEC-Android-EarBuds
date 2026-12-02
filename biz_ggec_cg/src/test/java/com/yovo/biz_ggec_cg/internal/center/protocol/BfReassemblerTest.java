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
    public void bigDataAssemblesSegmentsInOrder() {
        BfBigDataAssembler a = new BfBigDataAssembler();
        byte[] headerPayload = new byte[]{0x00, 0x04, 0x00, 0x00, 0x00, 0x07}; // segSize=4, totalSize=7
        BfFrame headerFrame = BfFrame.build(6, 7).sid(0xC7).cmdType(BfFlags.CMD_TYPE_ACK)
                .dataType(BfFlags.DATA_TYPE_BINARY).bigData(1).data(headerPayload).build();
        assertNull(a.feedFrame(BfCodec.decode(BfCodec.encode(headerFrame))));
        assertTrue(a.isActive());

        BfFrame seg0 = BfFrame.build(6, 7).sid(0xC7).cmdType(BfFlags.CMD_TYPE_ACK)
                .dataType(BfFlags.DATA_TYPE_BINARY).bigData(1)
                .data(new byte[]{0x00, 0x00, 1, 2, 3, 4}).build();
        assertNull(a.feedFrame(BfCodec.decode(BfCodec.encode(seg0))));

        BfFrame seg1 = BfFrame.build(6, 7).sid(0xC7).cmdType(BfFlags.CMD_TYPE_ACK)
                .dataType(BfFlags.DATA_TYPE_BINARY).bigData(1)
                .data(new byte[]{0x00, 0x01, 5, 6, 7}).build();
        byte[] full = a.feedFrame(BfCodec.decode(BfCodec.encode(seg1)));
        assertArrayEquals(new byte[]{1, 2, 3, 4, 5, 6, 7}, full);
    }

    @Test
    public void bigDataRejectsOutOfOrderSegment() {
        BfBigDataAssembler a = new BfBigDataAssembler();
        BfFrame headerFrame = BfFrame.build(6, 7).sid(0xC7).cmdType(BfFlags.CMD_TYPE_ACK)
                .dataType(BfFlags.DATA_TYPE_BINARY).bigData(1)
                .data(new byte[]{0x00, 0x04, 0x00, 0x00, 0x00, 0x07}).build();
        a.feedFrame(BfCodec.decode(BfCodec.encode(headerFrame)));

        BfFrame wrongSeg = BfFrame.build(6, 7).sid(0xC7).cmdType(BfFlags.CMD_TYPE_ACK)
                .dataType(BfFlags.DATA_TYPE_BINARY).bigData(1)
                .data(new byte[]{0x00, 0x01, 5, 6, 7}).build();
        assertNull(a.feedFrame(BfCodec.decode(BfCodec.encode(wrongSeg))));
    }
}
