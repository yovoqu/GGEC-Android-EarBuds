package com.yovo.biz_ggec_cg.internal.center.protocol;

/**
 * Immutable BF frame model. Field semantics mirror the legacy G01Protocol 1:1:
 * tag "BF", ver/bizVer default 0x12 (1.2), sid initialised to bizCmd on create,
 * bizCmd = (biz &lt;&lt; 5) | cmd, flag computed from the four bit groups.
 */
public final class BfFrame {

    public static final int DEFAULT_VERSION = 18; // 0x12 => protocol 1.2
    public static final int DEFAULT_BIZ_VERSION = 18;
    private static final byte[] TAG = {'B', 'F'};

    private final int ver;
    private final int sid;
    private final int bizVer;
    private final int bizCmd;
    private final int dataType;
    private final int cmdType;
    private final int reqType;
    private final int bigData;
    private final byte[] data;

    private BfFrame(Builder b) {
        this.ver = b.ver;
        this.sid = b.sid;
        this.bizVer = b.bizVer;
        this.bizCmd = b.bizCmd;
        this.dataType = b.dataType;
        this.cmdType = b.cmdType;
        this.reqType = b.reqType;
        this.bigData = b.bigData;
        this.data = b.data;
    }

    public static Builder build(int biz, int cmd) {
        return new Builder(biz, cmd);
    }

    public byte[] tag() {
        return TAG.clone();
    }

    public int ver() {
        return ver;
    }

    public int sid() {
        return sid;
    }

    public int bizVer() {
        return bizVer;
    }

    public int bizCmd() {
        return bizCmd;
    }

    public int biz() {
        return (bizCmd & 0xE0) >> 5;
    }

    public int cmd() {
        return bizCmd & 0x1F;
    }

    public int dataType() {
        return dataType;
    }

    public int cmdType() {
        return cmdType;
    }

    public int reqType() {
        return reqType;
    }

    public int bigData() {
        return bigData;
    }

    public int flag() {
        return BfFlags.flag(dataType, cmdType, reqType, bigData);
    }

    public byte[] data() {
        return data.clone();
    }

    public static final class Builder {
        private int ver = DEFAULT_VERSION;
        private int sid;
        private int bizVer = DEFAULT_BIZ_VERSION;
        private final int bizCmd;
        private int dataType = BfFlags.DATA_TYPE_NONE;
        private int cmdType = BfFlags.CMD_TYPE_REQ;
        private int reqType = BfFlags.REQ_TYPE_GETTER;
        private int bigData = 0;
        private byte[] data = new byte[0];

        private Builder(int biz, int cmd) {
            if (biz < 0 || biz > 7) {
                throw new IllegalArgumentException("biz out of range: " + biz);
            }
            if (cmd < 0 || cmd > 31) {
                throw new IllegalArgumentException("cmd out of range: " + cmd);
            }
            this.bizCmd = ((biz & 0x7) << 5) | (cmd & 0x1F);
            this.sid = this.bizCmd; // legacy: create() sets sid = bizCmd
        }

        public Builder ver(int v) {
            this.ver = v & 0xFF;
            return this;
        }

        public Builder sid(int v) {
            this.sid = v & 0xFF;
            return this;
        }

        public Builder bizVer(int v) {
            this.bizVer = v & 0xFF;
            return this;
        }

        public Builder dataType(int v) {
            this.dataType = v & 0xF;
            return this;
        }

        public Builder cmdType(int v) {
            this.cmdType = v & 0x3;
            return this;
        }

        public Builder reqType(int v) {
            this.reqType = v & 0x1;
            return this;
        }

        public Builder bigData(int v) {
            this.bigData = v & 0x1;
            return this;
        }

        public Builder data(byte[] v) {
            this.data = v == null ? new byte[0] : v.clone();
            return this;
        }

        public Builder data(byte v) {
            this.data = new byte[]{v};
            return this;
        }

        public BfFrame build() {
            return new BfFrame(this);
        }
    }
}
