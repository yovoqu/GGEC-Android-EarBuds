package com.yovo.biz_ggec_cg.internal.center.protocol;

/**
 * BF checksum. Legacy getCheckSum sums bytes as signed bytes (Java byte overflow == mod 256);
 * we reproduce it exactly: sum of signed bytes, take low 8 bits.
 */
public final class BfChecksum {

    private BfChecksum() {
    }

    /** Sum {@code bytes[from..]} as signed bytes, return low 8 bits. */
    public static int sum(byte[] bytes, int from) {
        int crc = 0;
        for (int i = from; i < bytes.length; i++) {
            crc += (byte) bytes[i];
        }
        return crc & 0xFF;
    }

    public static int sum(byte[] bytes) {
        return sum(bytes, 0);
    }

    public static boolean verify(byte[] frame) {
        if (frame == null || frame.length < 3) {
            return false;
        }
        return frame[0] == 0x42 && frame[1] == 0x46 && sum(frame, 3) == (frame[2] & 0xFF);
    }
}
