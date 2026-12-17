package com.yovo.biz_ggec_record.internal.protocol.model;

/** Parsed CAMERA (biz 6) response & indication models (immutable). */
public final class RecordCameraModels {

    private RecordCameraModels() {
    }

    public record SnapParams(int width, int height, int livePhoto, int hdr) {
    }

    public record VideoParams(int duration) {
    }

    public record AvParams(int audioRate, double videoFps) {
    }

    public record AvStatus(int status, int avType, int duration) {
    }

    /** CAMERA CmdLiveStatus（14）：直播状态 0=未录制（停止），1=录制中。 */
    public record LiveStatus(int status) {
    }

    public record BinaryPayload(byte[] data) {
        public BinaryPayload {
            data = data == null ? new byte[0] : data.clone();
        }
    }

    public record RawJson(String json) {
    }
}
