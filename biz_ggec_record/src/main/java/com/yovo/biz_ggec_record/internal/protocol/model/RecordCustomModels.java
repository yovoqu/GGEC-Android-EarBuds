package com.yovo.biz_ggec_record.internal.protocol.model;

/** Parsed CUSTOM (biz 5) response & indication models (immutable). */
public final class RecordCustomModels {

    private RecordCustomModels() {
    }

    public record AudioFile(String filename, String size, double duration, String url) {
    }

    public record RecordStatus(int status, double duration, String filename) {
    }

    public record Count(long count) {
    }

    public record BinaryPayload(byte[] data) {
        public BinaryPayload {
            data = data == null ? new byte[0] : data.clone();
        }
    }

    public record RawJson(String json) {
    }
}
