package com.yovo.biz_ggec_cg.internal.center.protocol.model;

/** Parsed AI (biz 7) response & indication models (immutable). */
public final class CgAiModels {

    private CgAiModels() {
    }

    public record TextEvent(String text) {
    }

    public record NetworkState(boolean online) {
    }

    public record TimeoutSeconds(int seconds) {
    }

    public record AiEnabled(boolean enabled) {
    }
}
