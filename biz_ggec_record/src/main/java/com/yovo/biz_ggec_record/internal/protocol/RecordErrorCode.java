package com.yovo.biz_ggec_record.internal.protocol;

/**
 * CG01 error codes (NCK payload, 1 byte) mapped to a category + symbol. Human text lives in the
 * UI resource layer, not here. Codes mirror the legacy G01ErrorCode table 1:1.
 */
public final class RecordErrorCode {

    public static final int ERR_NONE = 0;
    public static final int ERR_BUSY = 11;
    public static final int ERR_BAD_PARAM = 12;
    public static final int ERR_NOT_READY = 16;
    public static final int ERR_FAILED = 21;

    private RecordErrorCode() {
    }

    public enum Category {
        PROTOCOL, BUSINESS, CAMERA, FILE, RECORD, GENERIC
    }

    public static Category category(int code) {
        switch (code) {
            case 1: case 2: case 3: case 4: case 5: case 6: case 7: case 13: case 20:
                return Category.PROTOCOL;
            case 24: case 25: case 26:
                return Category.CAMERA;
            case 27: case 28: case 33:
                return Category.FILE;
            case 29: case 30:
                return Category.RECORD;
            case 8: case 9: case 10: case 11: case 12: case 14: case 15: case 16:
            case 17: case 18: case 19: case 21: case 22: case 23: case 31: case 32:
                return Category.BUSINESS;
            default:
                return Category.GENERIC;
        }
    }

    /** Stable ASCII symbol, never a user-facing sentence. */
    public static String symbol(int code) {
        switch (code) {
            case 1: return "NEED_MORE";
            case 2: return "REQ_TYPE_LEN";
            case 3: return "PROT_VERSION";
            case 4: return "BIZ_VERSION";
            case 5: return "PROT_LEN";
            case 6: return "PROT_CRC";
            case 7: return "INVALID_DATA_TYPE";
            case 8: return "BIZ_UNSUPPORTED";
            case 9: return "CMD_UNSUPPORTED";
            case 10: return "CMD_NOT_IMPLEMENTED";
            case 11: return "BUSY";
            case 12: return "BAD_PARAM";
            case 13: return "DATA_TYPE_MISMATCH";
            case 14: return "JSON_PARSE_FAILED";
            case 15: return "JSON_NOT_ARRAY";
            case 16: return "NOT_READY";
            case 17: return "NO_MEMORY";
            case 18: return "PAYLOAD_NOT_JSON";
            case 19: return "WRITE_NV";
            case 20: return "ILLEGAL_PACKAGE";
            case 21: return "FAILED";
            case 22: return "BOND_ANOTHER";
            case 23: return "UNEXPECTED";
            case 24: return "CAM_SNAP_FAILED";
            case 25: return "CAM_VIDEO_FAILED";
            case 26: return "CAM_GET_THUMB_FAILED";
            case 27: return "FILE_NOT_EXIST";
            case 28: return "FILE_READ";
            case 29: return "RECORD_START";
            case 30: return "RECORD_STOP";
            case 31: return "OTA_REFUSE";
            case 32: return "BOND_UUID";
            case 33: return "TRANSFER_IN_CALL";
            default: return "UNKNOWN_" + code;
        }
    }
}
