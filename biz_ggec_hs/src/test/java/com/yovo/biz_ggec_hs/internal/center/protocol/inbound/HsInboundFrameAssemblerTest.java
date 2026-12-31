package com.yovo.biz_ggec_hs.internal.center.protocol.inbound;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_ggec_hs.internal.center.protocol.ProtocolValues;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

public final class HsInboundFrameAssemblerTest {

    private static final String FRAME_A = "99EC98000201021234";          // 99EC98, len=2 bytes
    private static final String FRAME_B = "99EC890004010203041234";      // 99EC89, len=4 bytes
    private static final String COMBINED_BATTERY = "99EC8000030102030405061234"; // 固定 26 字符
    private static final String FIND_ALERT_LEFT_REPLY = "99EC8C000200011234";
    private static final String FIND_ALERT_STOP_REPLY = "99EC8C000202001234";
    /** 真机 HS02 实抓 113 字节 99ECBD 响应帧（无外层 2 字节总长度，顶层 TLV 直连前缀）。 */
    private static final String REAL_HS02_DUAL_PAGE_FRAME =
            "99ECBD"
                    + "010101"
                    + "020101"
                    + "030063"
                    + "02"
                    + "001CE6989FE69C9FE585ABE79A845265646D69204B34302047616D696E67"
                    + "01061721AF3D7A8C020101030101050101060101040100"
                    + "00146D6F746F726F6C6120656467652036302070726F"
                    + "01068E72CDDCA1C8020100030101050100060101040100"
                    + "1234";

    @Test
    public void completeFramePassesThroughUnchanged() {
        HsInboundFrameAssembler assembler = new HsInboundFrameAssembler();
        List<String> frames = assembler.accept(FRAME_A);
        assertEquals(List.of(FRAME_A), frames);
    }

    @Test
    public void fragmentedFrameIsReassembled() {
        HsInboundFrameAssembler assembler = new HsInboundFrameAssembler();
        List<String> collected = new ArrayList<>();
        for (int i = 0; i < FRAME_A.length(); i += 4) {
            int end = Math.min(FRAME_A.length(), i + 4);
            collected.addAll(assembler.accept(FRAME_A.substring(i, end)));
        }
        assertEquals(List.of(FRAME_A), collected);
    }

    @Test
    public void coalescedFramesAreSplit() {
        HsInboundFrameAssembler assembler = new HsInboundFrameAssembler();
        List<String> frames = assembler.accept(FRAME_A + FRAME_B);
        assertEquals(List.of(FRAME_A, FRAME_B), frames);
    }

    @Test
    public void combinedBatteryFixedLengthIsRecognized() {
        HsInboundFrameAssembler assembler = new HsInboundFrameAssembler();
        List<String> frames = assembler.accept(COMBINED_BATTERY);
        assertEquals(List.of(COMBINED_BATTERY), frames);
    }

    @Test
    public void realHs02DualConnectionPageFrameIsExtractedWithoutBlockingSubsequentCommands() {
        HsInboundFrameAssembler assembler = new HsInboundFrameAssembler();
        assertEquals(List.of(REAL_HS02_DUAL_PAGE_FRAME), assembler.accept(REAL_HS02_DUAL_PAGE_FRAME));
        assertEquals(List.of(FIND_ALERT_LEFT_REPLY), assembler.accept(FIND_ALERT_LEFT_REPLY));
        assertEquals(List.of(FIND_ALERT_STOP_REPLY), assembler.accept(FIND_ALERT_STOP_REPLY));
    }

    @Test
    public void fragmentedDualConnectionPageFrameIsReassembledByteByByte() {
        HsInboundFrameAssembler assembler = new HsInboundFrameAssembler();
        List<String> collected = new ArrayList<>();
        for (int i = 0; i < REAL_HS02_DUAL_PAGE_FRAME.length(); i += 2) {
            collected.addAll(assembler.accept(REAL_HS02_DUAL_PAGE_FRAME.substring(i, i + 2)));
        }
        assertEquals(List.of(REAL_HS02_DUAL_PAGE_FRAME), collected);
    }

    @Test
    public void dualConnectionPagePayloadContaining1234And99EcDoesNotSplitEarly() {
        // 设备名含 0x12 0x34 0x99 0xEC 四个敏感字节，TLV 长度步进必须完整跳过值区。
        String deviceTlv = "01"
                + "0004" + "123499EC"
                + "0106" + "AABBCCDDEEFF"
                + "020101" + "030101" + "040100" + "050100" + "060101";
        int listBytes = deviceTlv.length() / 2;
        String bdFrame = "99ECBD"
                + "010101"
                + "020700AABBCCDDEEFF"
                + "03" + String.format("%04X", listBytes) + deviceTlv
                + "1234";

        HsInboundFrameAssembler assembler = new HsInboundFrameAssembler();
        assertEquals(List.of(bdFrame, FIND_ALERT_LEFT_REPLY),
                assembler.accept(bdFrame + FIND_ALERT_LEFT_REPLY));
    }

    @Test
    public void garbagePrefixResyncsToValidFrame() {
        HsInboundFrameAssembler assembler = new HsInboundFrameAssembler();
        List<String> frames = assembler.accept("FF" + FRAME_A);
        assertEquals(List.of(FRAME_A), frames);
    }

    @Test
    public void garbagePrefixWithSmallLengthLikeBytesDoesNotStall() {
        // 复现缺陷：旧实现未先锚定 99EC，遇到 0101010201... 会把 0201 当作 513B 长度导致长期死等。
        HsInboundFrameAssembler assembler = new HsInboundFrameAssembler();
        String misleadingGarbage = "010101020101030063";
        assertEquals(List.of(FIND_ALERT_LEFT_REPLY),
                assembler.accept(misleadingGarbage + FIND_ALERT_LEFT_REPLY));
    }

    @Test
    public void split99AndEcHeaderAfterGarbageStillResyncs() {
        HsInboundFrameAssembler assembler = new HsInboundFrameAssembler();
        assertTrue(assembler.accept("AABB99").isEmpty());
        assertEquals(List.of(FIND_ALERT_LEFT_REPLY),
                assembler.accept(FIND_ALERT_LEFT_REPLY.substring(2)));
    }

    @Test
    public void nonHeaderHexEndingIn1234IsRejectedAsStandardFrame() {
        // 复现缺陷：010101 + 长度 0002 + 2 字节载荷 + 1234 不是 99EC 协议帧，绝不能通过校验。
        assertFalse(ProtocolValues.isStandardFrame("0101010002AABB1234"));
        assertFalse(ProtocolValues.isProtocolFrame("0101010002AABB1234"));
    }

    @Test
    public void staleMalformedHeaderIsEvictedAndTrappedValidFramesAreRescued() {
        AtomicLong nowMs = new AtomicLong(1_000L);
        HsInboundFrameAssembler assembler = new HsInboundFrameAssembler(
                nowMs::get, HsInboundFrameAssembler.DEFAULT_STALE_FRAGMENT_TIMEOUT_MS);

        // 模拟未知非标帧或截断帧：99ECFE 声称后续 0x0100 (256B) 载荷，但实际只有几字节。
        assertTrue(assembler.accept("99ECFE0100AABBCCDD").isEmpty());
        // 300ms 内到达的合法帧先被挂在残帧后等待（仍在正常分片窗口内）。
        nowMs.addAndGet(300L);
        assertTrue(assembler.accept(FRAME_A).isEmpty());
        // 超过 1500ms 仍未收齐：新包到达时自动跳过坏帧头，抢救被困合法帧并正常切出新包。
        nowMs.addAndGet(1_300L);
        assertEquals(List.of(FRAME_A, FIND_ALERT_LEFT_REPLY),
                assembler.accept(FIND_ALERT_LEFT_REPLY));
    }

    @Test
    public void partialFrameWaitsThenCompletes() {
        HsInboundFrameAssembler assembler = new HsInboundFrameAssembler();
        assertTrue(assembler.accept(FRAME_A.substring(0, 6)).isEmpty());
        assertEquals(List.of(FRAME_A), assembler.accept(FRAME_A.substring(6)));
    }

    @Test
    public void resetDropsPendingBuffer() {
        HsInboundFrameAssembler assembler = new HsInboundFrameAssembler();
        assertTrue(assembler.accept(FRAME_A.substring(0, 6)).isEmpty());
        assembler.reset();
        assertEquals(List.of(FRAME_B), assembler.accept(FRAME_B));
    }
}
