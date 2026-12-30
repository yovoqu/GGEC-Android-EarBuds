package com.yovo.biz_ggec_record.internal.protocol;

/**
 * BF checksum. Legacy getCheckSum sums bytes as signed bytes (Java byte overflow == mod 256);
 * we reproduce it exactly: sum of signed bytes, take low 8 bits.
 */
public final class BfChecksum {

    private BfChecksum() {
    }

    /** Sum {@code bytes[from..]} as signed bytes, return low 8 bits. */
    public static int sum(byte[] bytes, int from) {
        return sum(bytes, from, bytes.length - from);
    }

    /** Sum {@code bytes[from .. from+length)} as signed bytes, return low 8 bits. */
    public static int sum(byte[] bytes, int from, int length) {
        int crc = 0;
        int end = from + length;
        for (int i = from; i < end; i++) {
            crc += (byte) bytes[i];
        }
        return crc & 0xFF;
    }

    public static int sum(byte[] bytes) {
        return sum(bytes, 0, bytes.length);
    }

    public static boolean verify(byte[] frame) {
        return frame != null && verify(frame, 0, frame.length);
    }

    /** Zero-allocation BF frame header + checksum verification over {@code buf[offset .. offset+length)}. */
    public static boolean verify(byte[] buf, int offset, int length) {
        if (buf == null || offset < 0 || length < 3 || offset + length > buf.length) {
            return false;
        }
        return buf[offset] == 0x42
                && buf[offset + 1] == 0x46
                && sum(buf, offset + 3, length - 3) == (buf[offset + 2] & 0xFF);
    }
}
