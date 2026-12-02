package com.yovo.biz_ggec_record.internal.protocol.model;

/** Parsed OTA (biz 2) response & indication models (immutable). */
public final class RecordOtaModels {

    private RecordOtaModels() {
    }

    public record IspStatus(String file, int progress) {
    }

    public record BesStatus(int status) {
    }

    public record IspVerify(int result) {
    }
}
