package com.ggec.iot.domain.ai.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * 一次设备工具（Function Calling）的标准执行结果：
 * 承载结构化 JSON 输出、不可变媒体附件清单、结构化错误对象、面向大模型的防幻觉指引与人类可读摘要。
 */
public record AiToolResult(
        boolean ok,
        @NonNull String outputJson,
        @NonNull List<AiToolMediaAttachment> mediaAttachments,
        @Nullable AiToolError error,
        @Nullable String modelGuidance,
        @Nullable String displaySummary) {

    public AiToolResult {
        mediaAttachments = mediaAttachments == null ? List.of() : List.copyOf(mediaAttachments);
        modelGuidance = (modelGuidance != null && !modelGuidance.isBlank()) ? modelGuidance.trim() : null;
        displaySummary = (displaySummary != null && !displaySummary.isBlank()) ? displaySummary.trim() : null;
        if (ok) {
            outputJson = (outputJson == null || outputJson.isBlank()) ? "{}" : outputJson;
            error = null;
        } else {
            AiToolError resolvedError = error != null
                    ? error
                    : AiToolError.internal(
                            AiToolError.DEFAULT_CODE,
                            (outputJson != null && !outputJson.isBlank()) ? outputJson : "unknown error");
            error = resolvedError;
            outputJson = (outputJson == null || outputJson.isBlank())
                    ? buildErrorJson(resolvedError.code(), resolvedError.message())
                    : outputJson;
        }
    }

    @NonNull
    public static AiToolResult ok(@NonNull String outputJson) {
        return ok(outputJson, null, null);
    }

    @NonNull
    public static AiToolResult ok(
            @NonNull String outputJson,
            @Nullable String modelGuidance,
            @Nullable String displaySummary) {
        Objects.requireNonNull(outputJson, "outputJson");
        return new AiToolResult(true, outputJson, List.of(), null, modelGuidance, displaySummary);
    }

    @NonNull
    public static AiToolResult okWithAttachments(
            @NonNull String outputJson,
            @NonNull List<AiToolMediaAttachment> attachments,
            @Nullable String modelGuidance,
            @Nullable String displaySummary) {
        Objects.requireNonNull(outputJson, "outputJson");
        Objects.requireNonNull(attachments, "attachments");
        return new AiToolResult(true, outputJson, attachments, null, modelGuidance, displaySummary);
    }

    @NonNull
    public static AiToolResult okWithImage(
            @NonNull String outputJson,
            @NonNull byte[] imageBytes,
            @NonNull String mimeType) {
        Objects.requireNonNull(outputJson, "outputJson");
        Objects.requireNonNull(imageBytes, "imageBytes");
        String resolvedMime = (mimeType == null || mimeType.isBlank()) ? "image/jpeg" : mimeType.trim();
        return okWithAttachments(
                outputJson,
                List.of(new AiToolMediaAttachment(resolvedMime, imageBytes, 0L, false, null)),
                null,
                null);
    }

    @NonNull
    public static AiToolResult error(@NonNull AiToolError error) {
        Objects.requireNonNull(error, "error");
        return new AiToolResult(
                false,
                buildErrorJson(error.code(), error.message()),
                List.of(),
                error,
                null,
                null);
    }

    @NonNull
    public static AiToolResult error(@NonNull String reason) {
        return error(AiToolError.DEFAULT_CODE, reason);
    }

    @NonNull
    public static AiToolResult error(@NonNull String errorCode, @NonNull String message) {
        String code = (errorCode == null || errorCode.isBlank()) ? AiToolError.DEFAULT_CODE : errorCode.trim();
        String msg = (message == null || message.isBlank()) ? "unknown error" : message.trim();
        return error(AiToolError.internal(code, msg));
    }

    public boolean hasImage() {
        return !mediaAttachments.isEmpty()
                && mediaAttachments.get(0).byteLength() > 0
                && !mediaAttachments.get(0).mimeType().isBlank();
    }

    @Nullable
    public byte[] imageBytes() {
        return mediaAttachments.isEmpty() ? null : mediaAttachments.get(0).bytes();
    }

    @Nullable
    public String imageMimeType() {
        return mediaAttachments.isEmpty() ? null : mediaAttachments.get(0).mimeType();
    }

    @Nullable
    public String errorCode() {
        return error != null ? error.code() : null;
    }

    @Nullable
    public String errorMessage() {
        return error != null ? error.message() : null;
    }

    @NonNull
    private static String buildErrorJson(@NonNull String code, @NonNull String message) {
        return "{\"ok\":false,\"error\":\"" + escapeJson(code)
                + "\",\"message\":\"" + escapeJson(message) + "\"}";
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
