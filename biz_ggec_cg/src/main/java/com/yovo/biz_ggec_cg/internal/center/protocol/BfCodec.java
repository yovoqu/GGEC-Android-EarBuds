package com.yovo.biz_ggec_cg.internal.center.protocol;

import java.io.ByteArrayOutputStream;

/**
 * BF frame encoder + decoder. Strict 1:1 with the legacy
 * G01ProtocolPackUtils.packData / G01ProtocolDetailHelper detail parsing, including quirks:
 * <ul>
 *   <li>data type U64 (4) is decoded as a 6-byte payload (legacy dataLength = 6);</li>
 *   <li>checksum is the signed-byte sum of bytes[3..] compared against byte[2];</li>
 *   <li>the length field exists only when dataType &gt; 4 and payload is non-empty.</li>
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
        if (data.length > 0 && BfFlags.isVariableLength(f.dataType())) {
            out.write((data.length >>> 8) & 0xFF);
            out.write(data.length & 0xFF);
        }
        if (data.length > 0) {
            out.write(data, 0, data.length);
        }
        return out.toByteArray();
    }

    /** Legacy calCs: ver, sid, bizVer, bizCmd, flag, [len], data. */
    public static int checksum(BfFrame f) {
        byte[] data = f.data();
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        buf.write(f.ver() & 0xFF);
        buf.write(f.sid() & 0xFF);
        buf.write(f.bizVer() & 0xFF);
        buf.write(f.bizCmd() & 0xFF);
        buf.write(f.flag() & 0xFF);
        if (data.length > 0 && BfFlags.isVariableLength(f.dataType())) {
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
        if (header == null || header.length < 8) {
            return -1;
        }
        int dataType = header[7] & 0xF;
        if (!BfFlags.isVariableLength(dataType)) {
            return 8 + fixedDataLength(dataType);
        }
        if (header.length < 10) {
            return -1;
        }
        int len = ((header[8] & 0xFF) << 8) | (header[9] & 0xFF);
        return 10 + len;
    }

    /** Legacy mapping (quirk preserved: U64 -> 6). */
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
                return 6;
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
        int dataLength = fixedDataLength(dataType);
        if (variable) {
            if (bytes.length < 10) {
                return BfDecoded.of(headOk, csOk, false, ver, sid, bizVer, bizCmd, flag, 0, true,
                        cmdType == BfFlags.CMD_TYPE_NCK, false, 0, 0, 0, null, bytes.length);
            }
            dataLength = ((bytes[8] & 0xFF) << 8) | (bytes[9] & 0xFF);
            dataStart = 10;
        }
        boolean complete = bytes.length >= dataStart + dataLength;

        boolean nck = cmdType == BfFlags.CMD_TYPE_NCK;
        if (nck) {
            int errorCode = bytes.length > dataStart ? (bytes[dataStart] & 0xFF) : -1;
            return BfDecoded.of(headOk, csOk, complete, ver, sid, bizVer, bizCmd, flag, dataLength,
                    variable, true, false, errorCode, 0, 0, null, bytes.length);
        }
        if (bigData) {
            if (bytes.length < dataStart + 6) {
                return BfDecoded.of(headOk, csOk, complete, ver, sid, bizVer, bizCmd, flag, dataLength,
                        variable, false, true, 0, 0, 0, null, bytes.length);
            }
            int segSize = ((bytes[dataStart] & 0xFF) << 8) | (bytes[dataStart + 1] & 0xFF);
            int totalSize = ((bytes[dataStart + 2] & 0xFF) << 24) | ((bytes[dataStart + 3] & 0xFF) << 16)
                    | ((bytes[dataStart + 4] & 0xFF) << 8) | (bytes[dataStart + 5] & 0xFF);
            return BfDecoded.of(headOk, csOk, complete, ver, sid, bizVer, bizCmd, flag, dataLength,
                    variable, false, true, 0, segSize, totalSize, null, bytes.length);
        }

        byte[] data = null;
        if (dataLength > 0 && complete) {
            data = new byte[dataLength];
            System.arraycopy(bytes, dataStart, data, 0, dataLength);
        }
        return BfDecoded.of(headOk, csOk, complete, ver, sid, bizVer, bizCmd, flag, dataLength,
                variable, false, false, 0, 0, 0, data, bytes.length);
    }
}
