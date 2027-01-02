package com.ggec.iot.provider.biz_agent.node;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.yovo.biz_agent.model.media.MediaFrame;
import com.yovo.biz_agent.model.media.MediaModality;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Pure mapper translating raw/processed endpoint JPEG bytes into perceived {@link MediaFrame}
 * instances with visual feature metadata ({@code dHash64}, {@code lumaMean}, {@code lumaStd}).
 */
public final class ImageFramePerceptionMapper {

    private ImageFramePerceptionMapper() {
    }

    @NonNull
    public static String endpointImageSourceId(@NonNull AgentEndpointPort endpoint) {
        Objects.requireNonNull(endpoint, "endpoint");
        return endpoint.endpointId() + ":image";
    }

    @NonNull
    public static MediaFrame buildPerceivedImageFrame(
            @NonNull String sourceId,
            @NonNull byte[] jpegBytes,
            long timestampMs) {
        Objects.requireNonNull(sourceId, "sourceId");
        Objects.requireNonNull(jpegBytes, "jpegBytes");
        ImageFrameCompressor.ProcessedImage processed =
                ImageFrameCompressor.processForPerception(jpegBytes, "image/jpeg");
        return buildPerceivedImageFrame(sourceId, processed, timestampMs);
    }

    @NonNull
    static MediaFrame buildPerceivedImageFrame(
            @NonNull String sourceId,
            @NonNull ImageFrameCompressor.ProcessedImage processed,
            long timestampMs) {
        Objects.requireNonNull(sourceId, "sourceId");
        Objects.requireNonNull(processed, "processed");
        Map<String, String> metadata = new LinkedHashMap<>(3);
        if (processed.dHash64Hex() != null && !processed.dHash64Hex().isBlank()) {
            metadata.put(MediaFrame.META_VISUAL_DHASH64, processed.dHash64Hex());
        }
        if (processed.lumaMean() != null) {
            metadata.put(MediaFrame.META_VISUAL_LUMA_MEAN, String.format(Locale.US, "%.2f", processed.lumaMean()));
        }
        if (processed.lumaStd() != null) {
            metadata.put(MediaFrame.META_VISUAL_LUMA_STD, String.format(Locale.US, "%.2f", processed.lumaStd()));
        }
        return new MediaFrame(
                sourceId,
                MediaModality.IMAGE,
                "image/jpeg",
                processed.jpegBytes(),
                timestampMs,
                processed.width(),
                processed.height(),
                0L,
                metadata);
    }
}
