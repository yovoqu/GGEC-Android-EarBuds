package com.ggec.iot.domain.ai.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * 一次设备工具（Function Calling）的执行结果，可附带一张图片载荷供模型多模态理解。
 */
public record AiToolResult(boolean ok,
                           @NonNull String outputJson,
                           @Nullable byte[] imageBytes,
                           @Nullable String imageMimeType) {

    public AiToolResult {
        Objects.requireNonNull(outputJson, "outputJson");
        if (imageBytes != null) {
            imageBytes = imageBytes.clone();
        }
    }

    @NonNull
    public static AiToolResult ok(@NonNull String outputJson) {
        return new AiToolResult(true, outputJson, null, null);
    }

    @NonNull
    public static AiToolResult okWithImage(@NonNull String outputJson,
                                           @NonNull byte[] imageBytes,
                                           @NonNull String mimeType) {
        Objects.requireNonNull(imageBytes, "imageBytes");
        Objects.requireNonNull(mimeType, "mimeType");
        return new AiToolResult(true, outputJson, imageBytes, mimeType);
    }

    @NonNull
    public static AiToolResult error(@NonNull String reason) {
        String safe = reason == null ? "unknown error" : reason.replace("\\", "\\\\").replace("\"", "\\\"");
        return new AiToolResult(false, "{\"ok\":false,\"error\":\"" + safe + "\"}", null, null);
    }

    public boolean hasImage() {
        return imageBytes != null && imageBytes.length > 0
                && imageMimeType != null && !imageMimeType.isBlank();
    }
}
