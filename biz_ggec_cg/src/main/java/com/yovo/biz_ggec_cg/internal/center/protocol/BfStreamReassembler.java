package com.yovo.biz_ggec_cg.internal.center.protocol;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;

/**
 * Re-assembles BF frames from a byte stream (BLE notifications may split/merge frames).
 * Uses {@link BfCodec#frameLength(byte[])} to know the boundary; drops leading garbage one byte
 * at a time to resync. This replaces the legacy single-buffer accumulation in G01Receive.
 */
public final class BfStreamReassembler {

    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();

    public List<byte[]> feed(byte[] chunk) {
        List<byte[]> frames = new ArrayList<>();
        if (chunk != null && chunk.length > 0) {
            buffer.write(chunk, 0, chunk.length);
        }
        while (true) {
            byte[] buf = buffer.toByteArray();
            if (buf.length < 8) {
                break;
            }
            if ((buf[0] & 0xFF) != 0x42 || (buf[1] & 0xFF) != 0x46) {
                dropFirst(buf);
                continue;
            }
            int total = BfCodec.frameLength(buf);
            if (total < 0 || buf.length < total) {
                break;
            }
            byte[] frame = new byte[total];
            System.arraycopy(buf, 0, frame, 0, total);
            if (!BfChecksum.verify(frame)) {
                dropFirst(buf);
                continue;
            }
            frames.add(frame);
            replaceBuffer(buf, total);
        }
        return frames;
    }

    public void reset() {
        buffer.reset();
    }

    public int bufferedSize() {
        return buffer.size();
    }

    private void dropFirst(byte[] current) {
        replaceBuffer(current, 1);
    }

    private void replaceBuffer(byte[] current, int consumed) {
        buffer.reset();
        if (current.length > consumed) {
            buffer.write(current, consumed, current.length - consumed);
        }
    }
}
