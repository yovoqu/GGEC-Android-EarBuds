package com.yovo.biz_ggec_cg.internal.center.protocol.audio;

import com.yovo.biz_ggec_cg.api.CgAudio;

/**
 * Parses the two BLE audio channels (separate from the BF frame channel):
 * <ul>
 *   <li>audio stream characteristic: packets starting {@code FF FF} carry an Opus frame after a
 *       3-byte prefix (legacy G01AudioReceive.executeAudioStream 1:1);</li>
 *   <li>audio command characteristic: smart-voice config / start / stop (G01AudioReceive.executeCmd).</li>
 * </ul>
 */
public final class CgAudioParser {

    private static final byte[] SMART_VOICE_TAG =
            {0x00, (byte) 0x80, 0x29, 0x00, 0x0D, (byte) 0x80};

    private CgAudioParser() {
    }

    /** Returns the Opus payload, or null if this chunk is not an audio stream packet. */
    public static byte[] parseStream(byte[] data) {
        if (data == null || data.length < 4) {
            return null;
        }
        if ((data[0] & 0xFF) != 0xFF || (data[1] & 0xFF) != 0xFF) {
            return null;
        }
        byte[] opus = new byte[data.length - 3];
        System.arraycopy(data, 3, opus, 0, opus.length);
        return opus;
    }

    /**
     * Parses an audio command chunk. Returns {@link CgAudio.OpusConfig}, a {@link CgAudio.Event},
     * or null when unrecognised.
     */
    public static Object parseCmd(byte[] data) {
        if (data == null || data.length < 4) {
            return null;
        }
        if (startsWith(data, SMART_VOICE_TAG) && data.length >= 17) {
            int encodedFrameSize = data[12] & 0xFF;
            int pcmFrameSize = (data[13] & 0xFF) + ((data[14] & 0xFF) << 8);
            int frameCountPerXfer = (data[15] & 0xFF) + ((data[16] & 0xFF) << 8);
            return new CgAudio.OpusConfig(encodedFrameSize, pcmFrameSize, frameCountPerXfer);
        }
        if ((data[0] & 0xFF) == 0x05 && (data[1] & 0xFF) == 0x80
                && (data[2] & 0xFF) == 0x00 && (data[3] & 0xFF) == 0x00) {
            return CgAudio.Event.STOP_SMART_VOICE_STREAM;
        }
        if ((data[0] & 0xFF) == 0x04 && (data[1] & 0xFF) == 0x80
                && (data[2] & 0xFF) == 0x01 && (data[3] & 0xFF) == 0x00
                && data.length >= 5 && (data[4] & 0xFF) == 0x02) {
            return CgAudio.Event.START_SMART_VOICE_STREAM;
        }
        return null;
    }

    private static boolean startsWith(byte[] data, byte[] prefix) {
        if (data.length < prefix.length) {
            return false;
        }
        for (int i = 0; i < prefix.length; i++) {
            if (data[i] != prefix[i]) {
                return false;
            }
        }
        return true;
    }
}
