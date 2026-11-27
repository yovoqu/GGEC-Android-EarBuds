package com.yovo.biz_ggec_record.internal.rtsp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Locale;

/**
 * 解析 Control TX 下发的 US-ASCII 文本为 RTSP URL。
 * 接受 {@code RTSP rtsp://...} 或裸 {@code rtsp://...}。
 */
public final class RtspControlParser {

    private RtspControlParser() {
    }

    @Nullable
    public static String parseUrl(@NonNull String text) {
        String trimmed = text.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        String lower = trimmed.toLowerCase(Locale.US);
        if (lower.startsWith("rtsp ")) {
            trimmed = trimmed.substring(5).trim();
        }
        if (trimmed.toLowerCase(Locale.US).startsWith("rtsp://")) {
            return trimmed;
        }
        return null;
    }
}