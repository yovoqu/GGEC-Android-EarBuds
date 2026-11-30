package com.yovo.biz_ggec_cg.internal.center.protocol.audio;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_ggec_cg.api.CgAudio;

import org.junit.Test;

public class CgAudioParserTest {

    @Test
    public void streamStripsThreeBytePrefix() {
        byte[] chunk = {(byte) 0xFF, (byte) 0xFF, 0x11, 0x22, 0x33};
        assertArrayEquals(new byte[]{0x22, 0x33}, CgAudioParser.parseStream(chunk));
    }

    @Test
    public void nonStreamReturnsNull() {
        assertNull(CgAudioParser.parseStream(new byte[]{0x00, 0x01, 0x02, 0x03}));
    }

    @Test
    public void smartVoiceConfigParsed() {
        byte[] chunk = new byte[17];
        byte[] tag = {0x00, (byte) 0x80, 0x29, 0x00, 0x0D, (byte) 0x80};
        System.arraycopy(tag, 0, chunk, 0, tag.length);
        chunk[12] = (byte) 0x40; // encodedFrameSize 64
        chunk[13] = (byte) 0x20; // pcmFrameSize low
        chunk[14] = (byte) 0x01; // pcmFrameSize high -> 0x0120 = 288
        chunk[15] = (byte) 0x02; // frameCountPerXfer low
        chunk[16] = (byte) 0x00;
        Object parsed = CgAudioParser.parseCmd(chunk);
        assertTrue(parsed instanceof CgAudio.OpusConfig);
        CgAudio.OpusConfig config = (CgAudio.OpusConfig) parsed;
        assertEquals(64, config.encodedFrameSize());
        assertEquals(288, config.pcmFrameSize());
        assertEquals(2, config.frameCountPerXfer());
    }

    @Test
    public void startAndStopEvents() {
        assertEquals(CgAudio.Event.STOP_SMART_VOICE_STREAM,
                CgAudioParser.parseCmd(new byte[]{0x05, (byte) 0x80, 0x00, 0x00}));
        assertEquals(CgAudio.Event.START_SMART_VOICE_STREAM,
                CgAudioParser.parseCmd(new byte[]{0x04, (byte) 0x80, 0x01, 0x00, 0x02}));
    }
}
