package com.yovo.biz_ggec_record.internal.protocol;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_ggec_record.internal.protocol.aicmd.AiCommandCodec;
import com.yovo.biz_ggec_record.internal.protocol.basecmd.BaseCommandCodec;
import com.yovo.biz_ggec_record.internal.protocol.devcmd.DevCommandCodec;

import org.junit.Test;

public class BfCodecTest {

    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder();
        for (byte x : b) {
            sb.append(String.format("%02X", x & 0xFF));
        }
        return sb.toString();
    }

    private static byte[] bytes(int... v) {
        byte[] b = new byte[v.length];
        for (int i = 0; i < v.length; i++) {
            b[i] = (byte) v[i];
        }
        return b;
    }

    @Test
    public void versionFrameMatchesLegacyBytes() {
        byte[] frame = BfCodec.encode(BaseCommandCodec.version());
        assertArrayEquals(bytes(0x42, 0x46, 0x24, 0x12, 0x00, 0x12, 0x00, 0x00), frame);
        assertTrue(BfChecksum.verify(frame));
    }

    @Test
    public void infoFrameLayout() {
        byte[] frame = BfCodec.encode(DevCommandCodec.info());
        assertEquals("4246641220122000", hex(frame));
        BfDecoded d = BfCodec.decode(frame);
        assertTrue(d.headOk);
        assertTrue(d.csOk);
        assertTrue(d.complete);
        assertEquals(1, d.biz());
        assertEquals(0, d.cmd());
        assertEquals(BfFlags.CMD_TYPE_REQ, d.cmdType);
        assertEquals(BfFlags.REQ_TYPE_GETTER, d.reqType);
    }

    @Test
    public void u64DecodesEightBytes() {
        byte[] frame = BfCodec.encode(DevCommandCodec.timeSet(0x0102030405060708L));
        // no length field (dataType 4 is not variable)
        assertEquals(16, frame.length);
        assertEquals("4246CE12211221440102030405060708", hex(frame));
        BfDecoded d = BfCodec.decode(frame);
        assertEquals(BfFlags.DATA_TYPE_U64, d.dataType);
        assertEquals(8, d.len);
        assertEquals(8, d.data.length);
        assertArrayEquals(bytes(0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08), d.data);
        assertEquals(BfFlags.REQ_TYPE_SETTER, d.reqType);
    }

    @Test
    public void u8BacklightHasNoSetterBit() {
        byte[] frame = BfCodec.encode(DevCommandCodec.backlightSet(5));
        BfDecoded d = BfCodec.decode(frame);
        assertEquals(BfFlags.DATA_TYPE_U8, d.dataType);
        assertEquals(BfFlags.REQ_TYPE_GETTER, d.reqType); // legacy quirk: no setter bit
        assertEquals(5, d.data[0] & 0xFF);
    }

    @Test
    public void variableTextHasLengthField() {
        byte[] frame = BfCodec.encode(DevCommandCodec.bluetoothNameSet("AB"));
        assertEquals("42464B122E122E4600024142", hex(frame));
        BfDecoded d = BfCodec.decode(frame);
        assertTrue(d.variable);
        assertEquals(2, d.len);
        assertEquals("AB", new String(d.data));
        assertEquals(BfFlags.REQ_TYPE_SETTER, d.reqType);
    }

    @Test
    public void checksumDetectsCorruption() {
        byte[] frame = BfCodec.encode(DevCommandCodec.info());
        frame[frame.length - 1] ^= 0x7F; // no payload, so flip header? this flips flag/cmd
        assertFalse(BfChecksum.verify(frame));
    }

    @Test
    public void nckWithFlag0x20HasLength9AndDecodesErrorCode() {
        // Spec §2.1 NCK example: 42 46 <cs> 10 <sid> 10 <bizCmd> 20 <err>
        byte[] body = bytes(0x10, 0x05, 0x10, 0xE0, 0x20, RecordErrorCode.ERR_NOT_READY);
        int cs = BfChecksum.sum(body);
        byte[] frame = bytes(0x42, 0x46, cs, 0x10, 0x05, 0x10, 0xE0, 0x20, RecordErrorCode.ERR_NOT_READY);

        assertEquals(9, BfCodec.frameLength(frame));
        BfDecoded d = BfCodec.decode(frame);
        assertTrue(d.headOk);
        assertTrue(d.csOk);
        assertTrue(d.complete);
        assertTrue(d.nck);
        assertEquals(RecordErrorCode.ERR_NOT_READY, d.errorCode);
    }

    @Test
    public void aiNetworkIndMatchesSpec384() {
        byte[] onlineFrame = BfCodec.encode(AiCommandCodec.network(true));
        assertEquals(9, onlineFrame.length);
        assertTrue(BfChecksum.verify(onlineFrame));
        assertEquals(0xE2, onlineFrame[6] & 0xFF); // Biz=7, Cmd=2
        assertEquals(0x31, onlineFrame[7] & 0xFF); // IND (3<<4) | U8 (1)
        assertEquals(0x01, onlineFrame[8] & 0xFF); // online=1

        byte[] offlineFrame = BfCodec.encode(AiCommandCodec.network(false));
        assertEquals(9, offlineFrame.length);
        assertTrue(BfChecksum.verify(offlineFrame));
        assertEquals(0xE2, offlineFrame[6] & 0xFF);
        assertEquals(0x31, offlineFrame[7] & 0xFF);
        assertEquals(0x00, offlineFrame[8] & 0xFF); // offline=0
    }
}
