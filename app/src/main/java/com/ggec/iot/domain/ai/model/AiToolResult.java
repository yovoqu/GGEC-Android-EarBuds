package com.ggec.iot.domain.ai.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * 一次设备工具（Function Calling）的执行结果，可附带一张图片载荷供模型多模态理解，
 * 失败时携带结构化 {@code errorCode} 与纯文本 {@code errorMessage}，避免 JSON 双重嵌套。
 */
public record AiToolResult(
        boolean ok,
        @NonNull String outputJson,
        @Nullable byte[] imageBytes,
        @Nullable String imageMimeType,
        @Nullable String errorCode,
        @Nullable String errorMessage) {

    public AiToolResult(
            boolean ok,
            @NonNull String outputJson,
            @Nullable byte[] imageBytes,
            @Nullable String imageMimeType) {
        this(ok, outputJson, imageBytes, imageMimeType, ok ? null : "TOOL_ERROR", ok ? null : outputJson);
    }

    public AiToolResult {
        Objects.requireNonNull(outputJson, "outputJson");
        if (imageBytes != null) {
            imageBytes = imageBytes.clone();
        }
    }

    @NonNull
    public static AiToolResult ok(@NonNull String outputJson) {
        return new AiToolResult(true, outputJson, null, null, null, null);
    }

    @NonNull
    public static AiToolResult okWithImage(
            @NonNull String outputJson,
            @NonNull byte[] imageBytes,
            @NonNull String mimeType) {
        Objects.requireNonNull(imageBytes, "imageBytes");
        Objects.requireNonNull(mimeType, "mimeType");
        return new AiToolResult(true, outputJson, imageBytes, mimeType, null, null);
    }

    @NonNull
    public static AiToolResult error(@NonNull String reason) {
        return error("DEVICE_TOOL_ERR", reason);
    }

    @NonNull
    public static AiToolResult error(@NonNull String errorCode, @NonNull String message) {
        String code = (errorCode == null || errorCode.isBlank()) ? "DEVICE_TOOL_ERR" : errorCode.trim();
        String msg = (message == null || message.isBlank()) ? "unknown error" : message.trim();
        String json = "{\"ok\":false,\"error\":\"" + escapeJson(code)
                + "\",\"message\":\"" + escapeJson(msg) + "\"}";
        return new AiToolResult(false, json, null, null, code, msg);
    }

    public boolean hasImage() {
        return imageBytes != null && imageBytes.length > 0
                && imageMimeType != null && !imageMimeType.isBlank();
    }

    @NonNull
    private static String escapeJson(@NonNull String raw) {
        StringBuilder sb = new StringBuilder(raw.length() + 8);
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(' ');
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }
}
