package com.yovo.biz_ggec_record.internal.protocol.model;

/** Parsed DEBUG (biz 4) response models (immutable). Debug-variant only. */
public final class RecordDebugModels {

    private RecordDebugModels() {
    }

    public record EmmcLogState(boolean enabled) {
    }

    public record TextResult(String text) {
    }

    public record BinaryPayload(byte[] data) {
        public BinaryPayload {
            data = data == null ? new byte[0] : data.clone();
        }
    }

    public record RawJson(String json) {
    }
}
