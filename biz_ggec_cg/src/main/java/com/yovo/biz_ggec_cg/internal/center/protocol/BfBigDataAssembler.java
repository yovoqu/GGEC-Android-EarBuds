package com.yovo.biz_ggec_cg.internal.center.protocol;

import java.io.ByteArrayOutputStream;
import java.util.Arrays;

/**
 * Re-assembles big-data ACK payloads per CG01 spec v1.51 §2.1.1 (flag bit7 = 1).
 * <ul>
 *   <li>Header frame: payload {@code segSize(2B) + totalSize(4B)}.</li>
 *   <li>Data frames: matching {@code (sid, bizCmd, flag)} and payload {@code segIndex(2B) + data}.</li>
 * </ul>
 */
public final class BfBigDataAssembler {

    private final ByteArrayOutputStream payload = new ByteArrayOutputStream();
    private boolean active;
    private int sid;
    private int bizCmd;
    private int flag;
    private int segSize;
    private int totalSize;
    private int expectedSegIndex;

    public void start(int sid, int bizCmd, int flag, int segSize, int totalSize) {
        this.active = true;
        this.sid = sid;
        this.bizCmd = bizCmd;
        this.flag = flag;
        this.segSize = segSize;
        this.totalSize = totalSize;
        this.expectedSegIndex = 0;
        this.payload.reset();
    }

    public boolean isActive() {
        return active;
    }

    public int sid() {
        return sid;
    }

    public int bizCmd() {
        return bizCmd;
    }

    public int segSize() {
        return segSize;
    }

    public int totalSize() {
        return totalSize;
    }

    /**
     * Feed one decoded big-data frame. Returns the assembled payload when complete,
     * or {@code null} if more segments are needed or the segment was invalid.
     */
    public byte[] feedFrame(BfDecoded decoded) {
        if (decoded == null || decoded.bigData != 1 || decoded.data == null) {
            return null;
        }
        if (!active) {
            if (decoded.data.length == 6 && decoded.totalSize > 0 && decoded.segSize > 0) {
                start(decoded.sid, decoded.bizCmd, decoded.flag, decoded.segSize, decoded.totalSize);
            }
            return null;
        }
        if (decoded.sid != sid || decoded.bizCmd != bizCmd || decoded.flag != flag) {
            return null;
        }
        if (decoded.data.length < 2) {
            reset();
            return null;
        }
        int segIndex = ((decoded.data[0] & 0xFF) << 8) | (decoded.data[1] & 0xFF);
        if (segIndex != expectedSegIndex) {
            reset();
            return null;
        }
        expectedSegIndex++;
        int dataLen = decoded.data.length - 2;
        if (dataLen > 0) {
            payload.write(decoded.data, 2, dataLen);
        }
        if (payload.size() >= totalSize) {
            byte[] full = Arrays.copyOf(payload.toByteArray(), totalSize);
            reset();
            return full;
        }
        return null;
    }

    public void reset() {
        active = false;
        sid = 0;
        bizCmd = 0;
        flag = 0;
        segSize = 0;
        totalSize = 0;
        expectedSegIndex = 0;
        payload.reset();
    }
}
