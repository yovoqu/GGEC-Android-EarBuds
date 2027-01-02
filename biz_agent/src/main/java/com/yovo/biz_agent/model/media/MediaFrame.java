package com.yovo.biz_agent.model.media;

import androidx.annotation.NonNull;

import java.util.Map;
import java.util.Objects;

/**
 * 统一不可变原始媒体输入帧信封（承载图像、视频片段、文档页、传感遥测等任意非 PCM 感知数据）。
 */
public record MediaFrame(
        @NonNull String sourceId,
        @NonNull MediaModality modality,
        @NonNull String mimeType,
        @NonNull byte[] payload,
        long timestampMs,
        int width,
        int height,
        long durationMs,
        @NonNull Map<String, String> metadata) {

    /** 16-character hexadecimal 64-bit perceptual difference hash (dHash) computed on edge pixel data. */
    public static final String META_VISUAL_DHASH64 = "visual.dhash64";
    /** Mean grayscale luminance (0..255) computed on edge pixel data. */
    public static final String META_VISUAL_LUMA_MEAN = "visual.luma_mean";
    /** Grayscale luminance standard deviation (0..128) computed on edge pixel data. */
    public static final String META_VISUAL_LUMA_STD = "visual.luma_std";

    public MediaFrame {
        Objects.requireNonNull(sourceId, "sourceId");
        Objects.requireNonNull(modality, "modality");
        Objects.requireNonNull(mimeType, "mimeType");
        Objects.requireNonNull(payload, "payload");
        payload = payload.clone();
        metadata = Map.copyOf(Objects.requireNonNull(metadata, "metadata"));
        width = Math.max(0, width);
        height = Math.max(0, height);
        durationMs = Math.max(0L, durationMs);
    }

    @Override
    @NonNull
    public byte[] payload() {
        return payload.clone();
    }

    @NonNull
    public static MediaFrame image(
            @NonNull String sourceId,
            @NonNull byte[] bytes,
            @NonNull String mimeType,
            long timestampMs) {
        return new MediaFrame(sourceId, MediaModality.IMAGE, mimeType, bytes, timestampMs, 0, 0, 0L, Map.of());
    }

    @NonNull
    public static MediaFrame video(
            @NonNull String sourceId,
            @NonNull byte[] bytes,
            @NonNull String mimeType,
            long timestampMs,
            long durationMs,
            @NonNull Map<String, String> metadata) {
        return new MediaFrame(sourceId, MediaModality.VIDEO, mimeType, bytes, timestampMs, 0, 0, durationMs, metadata);
    }

    @NonNull
    public static MediaFrame document(
            @NonNull String sourceId,
            @NonNull byte[] bytes,
            @NonNull String mimeType,
            long timestampMs,
            @NonNull Map<String, String> metadata) {
        return new MediaFrame(sourceId, MediaModality.DOCUMENT, mimeType, bytes, timestampMs, 0, 0, 0L, metadata);
    }

    @NonNull
    public static MediaFrame telemetry(
            @NonNull String sourceId,
            @NonNull byte[] utf8Json,
            long timestampMs,
            @NonNull Map<String, String> metadata) {
        return new MediaFrame(sourceId, MediaModality.TELEMETRY, "application/json", utf8Json, timestampMs, 0, 0, 0L, metadata);
    }
}
