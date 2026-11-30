package com.yovo.biz_ggec_cg.internal.center.protocol;

import java.io.ByteArrayOutputStream;

/**
 * Re-assembles big-data payloads (flag bit7=1). The first frame carries
 * {@code segSize(2B) + totalSize(4B)} in its data; following frames may carry a 12-byte BF-like
 * header that is stripped. Returns the full payload once {@code totalSize} bytes are collected.
 */
public final class BfBigDataAssembler {

    private final ByteArrayOutputStream payload = new ByteArrayOutputStream();
    private boolean active;
    private int segSize;
    private int totalSize;

    public void prepare(int segSize, int totalSize) {
        this.active = true;
        this.segSize = segSize;
        this.totalSize = totalSize;
        this.payload.reset();
    }

    public boolean isActive() {
        return active;
    }

    public int segSize() {
        return segSize;
    }

    public int totalSize() {
        return totalSize;
    }

    /** Feed one BLE chunk; returns the full payload when complete, else null. */
    public byte[] feed(byte[] chunk) {
        if (!active || chunk == null) {
            return null;
        }
        if (chunk.length >= 12 && (chunk[0] & 0xFF) == 0x42 && (chunk[1] & 0xFF) == 0x46) {
            payload.write(chunk, 12, chunk.length - 12);
        } else {
            payload.write(chunk, 0, chunk.length);
        }
        if (payload.size() >= totalSize && totalSize > 0) {
            byte[] full = payload.toByteArray();
            reset();
            return full;
        }
        return null;
    }

    public void reset() {
        active = false;
        segSize = 0;
        totalSize = 0;
        payload.reset();
    }
}
