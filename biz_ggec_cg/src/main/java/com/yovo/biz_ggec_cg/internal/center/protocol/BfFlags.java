package com.yovo.biz_ggec_cg.internal.center.protocol;

/**
 * BF frame flag bit definitions.
 *
 * <p>flag = (bigData &lt;&lt; 7) | (reqType &lt;&lt; 6) | (cmdType &lt;&lt; 4) | dataType
 * Mirrors the legacy G01Protocol.getFlag() computation exactly (strict 1:1).</p>
 */
public final class BfFlags {

    private BfFlags() {
    }

    // Bit0~3 data type
    public static final int DATA_TYPE_NONE = 0;
    public static final int DATA_TYPE_U8 = 1;
    public static final int DATA_TYPE_U16 = 2;
    public static final int DATA_TYPE_U32 = 3;
    public static final int DATA_TYPE_U64 = 4;
    public static final int DATA_TYPE_BINARY = 5;
    public static final int DATA_TYPE_PLAIN_TEXT = 6;
    public static final int DATA_TYPE_JSON = 7;

    // Bit4~5 message type
    public static final int CMD_TYPE_REQ = 0;
    public static final int CMD_TYPE_ACK = 1;
    public static final int CMD_TYPE_NCK = 2;
    public static final int CMD_TYPE_IND = 3;

    // Bit6 getter/setter
    public static final int REQ_TYPE_GETTER = 0;
    public static final int REQ_TYPE_SETTER = 1;

    public static int flag(int dataType, int cmdType, int reqType, int bigData) {
        return ((bigData & 0x1) << 7) | ((reqType & 0x1) << 6) | ((cmdType & 0x3) << 4) | (dataType & 0xF);
    }

    public static int dataType(int flag) {
        return flag & 0xF;
    }

    public static int cmdType(int flag) {
        return (flag >> 4) & 0x3;
    }

    public static int reqType(int flag) {
        return (flag >> 6) & 0x1;
    }

    public static int bigData(int flag) {
        return (flag >> 7) & 0x1;
    }

    public static boolean isVariableLength(int dataType) {
        return dataType > 4;
    }
}
