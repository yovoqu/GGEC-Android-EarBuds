package com.yovo.biz_ggec_record.internal.protocol.customcmd;

import com.yovo.biz_ggec_record.internal.protocol.JsonLite;
import com.yovo.biz_ggec_record.internal.protocol.model.RecordCustomModels;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/** CUSTOM (biz 5) response & indication parser per CG01 spec v1.51 §3.6. */
public final class CustomCommandParser {

    private CustomCommandParser() {
    }

    public static Object parse(int cmd, byte[] data) {
        switch (cmd) {
            case 1: // RecordStop
                return parseAudioFile(data);
            case 2: // RecordStatus
                return parseRecordStatus(data);
            case 3: // GetAudioList
            case 6: // KeySettings
            case 7: // KeyGettings
                return data != null && data.length > 0
                        ? new RecordCustomModels.RawJson(new String(data, StandardCharsets.UTF_8)) : null;
            case 4: // GetAudio
                return data != null ? new RecordCustomModels.BinaryPayload(data) : null;
            case 11: // GetAudioCount (U32)
                return parseU32Count(data);
            default:
                return null;
        }
    }

    private static RecordCustomModels.AudioFile parseAudioFile(byte[] data) {
        if (data == null || data.length == 0) {
            return null;
        }
        Map<String, String> m = JsonLite.flatObject(new String(data, StandardCharsets.UTF_8));
        return new RecordCustomModels.AudioFile(
                JsonLite.getString(m, "filename", ""),
                JsonLite.getString(m, "size", ""),
                parseDouble(JsonLite.getString(m, "duration", "0")),
                JsonLite.getString(m, "url", ""));
    }

    private static RecordCustomModels.RecordStatus parseRecordStatus(byte[] data) {
        if (data == null || data.length == 0) {
            return null;
        }
        Map<String, String> m = JsonLite.flatObject(new String(data, StandardCharsets.UTF_8));
        return new RecordCustomModels.RecordStatus(
                JsonLite.getInt(m, "status", 0),
                parseDouble(JsonLite.getString(m, "duration", "0")),
                JsonLite.getString(m, "filename", ""));
    }

    private static RecordCustomModels.Count parseU32Count(byte[] data) {
        if (data == null || data.length < 4) {
            return null;
        }
        long count = ((data[0] & 0xFFL) << 24)
                | ((data[1] & 0xFFL) << 16)
                | ((data[2] & 0xFFL) << 8)
                | (data[3] & 0xFFL);
        return new RecordCustomModels.Count(count);
    }

    private static double parseDouble(String raw) {
        try {
            return Double.parseDouble(raw);
        } catch (NumberFormatException e) {
            return 0.0;
        }
    }
}
