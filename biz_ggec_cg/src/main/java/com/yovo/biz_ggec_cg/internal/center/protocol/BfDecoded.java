package com.yovo.biz_ggec_cg.internal.center.protocol;

/** Result of parsing one BF frame from raw bytes. All fields are read-only observations. */
public final class BfDecoded {

    public final boolean headOk;
    public final boolean csOk;
    public final boolean complete;
    public final int ver;
    public final int sid;
    public final int bizVer;
    public final int bizCmd;
    public final int flag;
    public final int dataType;
    public final int cmdType;
    public final int reqType;
    public final int bigData;
    public final int len;
    public final boolean variable;
    public final boolean nck;
    public final boolean bigDataHeader;
    public final int errorCode;
    public final int segSize;
    public final int totalSize;
    public final byte[] data;
    public final int rawLength;

    private BfDecoded(boolean headOk, boolean csOk, boolean complete, int ver, int sid, int bizVer,
                      int bizCmd, int flag, int dataType, int cmdType, int reqType, int bigData,
                      int len, boolean variable, boolean nck, boolean bigDataHeader,
                      int errorCode, int segSize, int totalSize, byte[] data, int rawLength) {
        this.headOk = headOk;
        this.csOk = csOk;
        this.complete = complete;
        this.ver = ver;
        this.sid = sid;
        this.bizVer = bizVer;
        this.bizCmd = bizCmd;
        this.flag = flag;
        this.dataType = dataType;
        this.cmdType = cmdType;
        this.reqType = reqType;
        this.bigData = bigData;
        this.len = len;
        this.variable = variable;
        this.nck = nck;
        this.bigDataHeader = bigDataHeader;
        this.errorCode = errorCode;
        this.segSize = segSize;
        this.totalSize = totalSize;
        this.data = data;
        this.rawLength = rawLength;
    }

    public static BfDecoded invalid(int rawLength) {
        return new BfDecoded(false, false, false, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                false, false, false, 0, 0, 0, null, rawLength);
    }

    public static BfDecoded of(boolean headOk, boolean csOk, boolean complete, int ver, int sid,
                               int bizVer, int bizCmd, int flag, int len, boolean variable,
                               boolean nck, boolean bigDataHeader, int errorCode, int segSize,
                               int totalSize, byte[] data, int rawLength) {
        return new BfDecoded(headOk, csOk, complete, ver, sid, bizVer, bizCmd, flag,
                BfFlags.dataType(flag), BfFlags.cmdType(flag), BfFlags.reqType(flag),
                BfFlags.bigData(flag), len, variable, nck, bigDataHeader, errorCode, segSize,
                totalSize, data, rawLength);
    }

    public int biz() {
        return (bizCmd & 0xE0) >> 5;
    }

    public int cmd() {
        return bizCmd & 0x1F;
    }
}
