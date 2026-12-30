package com.yovo.biz_ggec_record.internal.protocol;

import java.io.ByteArrayOutputStream;

/**
 * BF frame encoder + decoder per CG01 protocol spec v1.51 §2.1:
 * <ul>
 *   <li>fixed types (0..4): NONE(0B), U8(1B), U16(2B), U32(4B), U64(8B), no length field;</li>
 *   <li>variable types (5..7): BINARY, PLAIN_TEXT, JSON always carry a 2-byte big-endian length;</li>
 *   <li>checksum is the low 8 bits of the sum of bytes[3..] (signed/unsigned mod 256).</li>
 * </ul>
 */
public final class BfCodec {

    private BfCodec() {
    }

    public static byte[] encode(BfFrame f) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.write('B');
        out.write('F');
        out.write(checksum(f) & 0xFF);
        out.write(f.ver() & 0xFF);
        out.write(f.sid() & 0xFF);
        out.write(f.bizVer() & 0xFF);
        out.write(f.bizCmd() & 0xFF);
        out.write(f.flag() & 0xFF);
        byte[] data = f.data();
        if (BfFlags.isVariableLength(f.dataType())) {
            out.write((data.length >>> 8) & 0xFF);
            out.write(data.length & 0xFF);
        }
        if (data.length > 0) {
            out.write(data, 0, data.length);
        }
        return out.toByteArray();
    }

    /** Checksum over ver, sid, bizVer, bizCmd, flag, [len], data. */
    public static int checksum(BfFrame f) {
        byte[] data = f.data();
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        buf.write(f.ver() & 0xFF);
        buf.write(f.sid() & 0xFF);
        buf.write(f.bizVer() & 0xFF);
        buf.write(f.bizCmd() & 0xFF);
        buf.write(f.flag() & 0xFF);
        if (BfFlags.isVariableLength(f.dataType())) {
            buf.write((data.length >>> 8) & 0xFF);
            buf.write(data.length & 0xFF);
        }
        if (data.length > 0) {
            buf.write(data, 0, data.length);
        }
        return BfChecksum.sum(buf.toByteArray());
    }

    /** Total wire length of a frame given its first 8 bytes (needs 10 bytes for variable types). */
    public static int frameLength(byte[] header) {
        return header == null ? -1 : frameLength(header, 0, header.length);
    }

    /**
     * Zero-allocation wire length probe starting at {@code buf[offset]} with {@code available} readable bytes.
     *
     * @return total frame length in bytes, or {@code -1} if more header bytes are needed
     */
    public static int frameLength(byte[] buf, int offset, int available) {
        if (buf == null || offset < 0 || available < 8 || offset + available > buf.length) {
            return -1;
        }
        int flag = buf[offset + 7] & 0xFF;
        int dataType = BfFlags.dataType(flag);
        int cmdType = BfFlags.cmdType(flag);
        if (cmdType == BfFlags.CMD_TYPE_NCK && dataType == BfFlags.DATA_TYPE_NONE) {
            // Spec §2.1: NCK carries a 1-byte error code even when flag is 0x20 (NCK + NONE).
            return 9;
        }
        if (!BfFlags.isVariableLength(dataType)) {
            return 8 + fixedDataLength(dataType);
        }
        if (available < 10) {
            return -1;
        }
        int len = ((buf[offset + 8] & 0xFF) << 8) | (buf[offset + 9] & 0xFF);
        return 10 + len;
    }

    /** Fixed payload byte length per spec §2.1 (U64 = 8 bytes). */
    public static int fixedDataLength(int dataType) {
        switch (dataType) {
            case BfFlags.DATA_TYPE_NONE:
                return 0;
            case BfFlags.DATA_TYPE_U8:
                return 1;
            case BfFlags.DATA_TYPE_U16:
                return 2;
            case BfFlags.DATA_TYPE_U32:
                return 4;
            case BfFlags.DATA_TYPE_U64:
                return 8;
            default:
                return 0;
        }
    }

    public static BfDecoded decode(byte[] bytes) {
        if (bytes == null || bytes.length < 3) {
            return BfDecoded.invalid(bytes == null ? 0 : bytes.length);
        }
        boolean headOk = (bytes[0] & 0xFF) == 0x42 && (bytes[1] & 0xFF) == 0x46;
        boolean csOk = headOk && BfChecksum.sum(bytes, 3) == (bytes[2] & 0xFF);
        if (!headOk || bytes.length < 8) {
            return BfDecoded.of(headOk, csOk, false, 0, 0, 0, 0, 0, 0, false, false, false, 0, 0, 0, null, bytes.length);
        }
        int ver = bytes[3] & 0xFF;
        int sid = bytes[4] & 0xFF;
        int bizVer = bytes[5] & 0xFF;
        int bizCmd = bytes[6] & 0xFF;
        int flag = bytes[7] & 0xFF;
        int dataType = BfFlags.dataType(flag);
        int cmdType = BfFlags.cmdType(flag);
        int reqType = BfFlags.reqType(flag);
        boolean bigData = BfFlags.bigData(flag) == 1;
        boolean variable = BfFlags.isVariableLength(dataType);

        int dataStart = 8;
        boolean nck = cmdType == BfFlags.CMD_TYPE_NCK;
        int dataLength = (nck && dataType == BfFlags.DATA_TYPE_NONE) ? 1 : fixedDataLength(dataType);
        if (variable) {
            if (bytes.length < 10) {
                return BfDecoded.of(headOk, csOk, false, ver, sid, bizVer, bizCmd, flag, 0, true,
                        nck, false, 0, 0, 0, null, bytes.length);
            }
            dataLength = ((bytes[8] & 0xFF) << 8) | (bytes[9] & 0xFF);
            dataStart = 10;
        }
        boolean complete = bytes.length >= dataStart + dataLength;

        if (nck) {
            int errorCode = bytes.length > dataStart ? (bytes[dataStart] & 0xFF) : -1;
            return BfDecoded.of(headOk, csOk, complete, ver, sid, bizVer, bizCmd, flag, dataLength,
                    variable, true, false, errorCode, 0, 0, null, bytes.length);
        }
        byte[] data = null;
        if (dataLength > 0 && complete) {
            data = new byte[dataLength];
            System.arraycopy(bytes, dataStart, data, 0, dataLength);
        }
        int segSize = 0;
        int totalSize = 0;
        if (bigData && data != null && data.length >= 6) {
            segSize = ((data[0] & 0xFF) << 8) | (data[1] & 0xFF);
            totalSize = ((data[2] & 0xFF) << 24) | ((data[3] & 0xFF) << 16)
                    | ((data[4] & 0xFF) << 8) | (data[5] & 0xFF);
        }
        return BfDecoded.of(headOk, csOk, complete, ver, sid, bizVer, bizCmd, flag, dataLength,
                variable, false, bigData, 0, segSize, totalSize, data, bytes.length);
    }
}
