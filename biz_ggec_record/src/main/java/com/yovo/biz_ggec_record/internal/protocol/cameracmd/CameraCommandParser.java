package com.yovo.biz_ggec_record.internal.protocol.cameracmd;

import com.yovo.biz_ggec_record.internal.protocol.JsonLite;
import com.yovo.biz_ggec_record.internal.protocol.model.RecordCameraModels;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/** CAMERA (biz 6) response & indication parser per AI pendant spec v1.01 §3.7. */
public final class CameraCommandParser {

    private CameraCommandParser() {
    }

    public static Object parse(int cmd, byte[] data) {
        switch (cmd) {
            case 0: // SnapParams
                return parseSnapParams(data);
            case 1: // VideoParams
                return parseVideoParams(data);
            case 2: // Snap IND
            case 3: // Scan IND
            case 5: // Video IND
                return data != null && data.length > 0
                        ? new RecordCameraModels.RawJson(new String(data, StandardCharsets.UTF_8)) : null;
            case 7: // Thumb
            case 8: // Photo
                return data != null ? new RecordCameraModels.BinaryPayload(data) : null;
            case 11: // AVParams
                return parseAvParams(data);
            case 13: // AVStatus
                return parseAvStatus(data);
            case 14: // LiveStatus
                return parseLiveStatus(data);
            default:
                return null;
        }
    }

    private static RecordCameraModels.SnapParams parseSnapParams(byte[] data) {
        if (data == null || data.length == 0) {
            return null;
        }
        Map<String, String> m = JsonLite.flatObject(new String(data, StandardCharsets.UTF_8));
        return new RecordCameraModels.SnapParams(
                JsonLite.getInt(m, "width", 0),
                JsonLite.getInt(m, "height", 0),
                JsonLite.getInt(m, "live_photo", 0),
                JsonLite.getInt(m, "hdr", 0));
    }

    private static RecordCameraModels.VideoParams parseVideoParams(byte[] data) {
        if (data == null || data.length == 0) {
            return null;
        }
        Map<String, String> m = JsonLite.flatObject(new String(data, StandardCharsets.UTF_8));
        return new RecordCameraModels.VideoParams(JsonLite.getInt(m, "duration", 0));
    }

    private static RecordCameraModels.AvParams parseAvParams(byte[] data) {
        if (data == null || data.length == 0) {
            return null;
        }
        Map<String, String> m = JsonLite.flatObject(new String(data, StandardCharsets.UTF_8));
        double fps;
        try {
            fps = Double.parseDouble(JsonLite.getString(m, "video_fps", "0"));
        } catch (NumberFormatException e) {
            fps = 0.0;
        }
        return new RecordCameraModels.AvParams(JsonLite.getInt(m, "audio_rate", 0), fps);
    }

    private static RecordCameraModels.AvStatus parseAvStatus(byte[] data) {
        if (data == null || data.length == 0) {
            return null;
        }
        Map<String, String> m = JsonLite.flatObject(new String(data, StandardCharsets.UTF_8));
        return new RecordCameraModels.AvStatus(
                JsonLite.getInt(m, "status", 0),
                JsonLite.getInt(m, "av_type", 0),
                JsonLite.getInt(m, "duration", 0));
    }

    private static RecordCameraModels.LiveStatus parseLiveStatus(byte[] data) {
        if (data == null || data.length == 0) {
            return null;
        }
        Map<String, String> m = JsonLite.flatObject(new String(data, StandardCharsets.UTF_8));
        return new RecordCameraModels.LiveStatus(JsonLite.getInt(m, "status", 0));
    }
}
