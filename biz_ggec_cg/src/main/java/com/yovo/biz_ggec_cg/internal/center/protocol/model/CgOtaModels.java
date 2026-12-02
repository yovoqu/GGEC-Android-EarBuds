package com.yovo.biz_ggec_cg.internal.center.protocol.model;

/** Parsed OTA (biz 2) response & indication models (immutable). */
public final class CgOtaModels {

    private CgOtaModels() {
    }

    public record IspStatus(String file, int progress) {
    }

    public record BesStatus(int status) {
    }

    public record IspVerify(int result) {
    }
}
