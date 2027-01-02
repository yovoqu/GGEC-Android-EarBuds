package com.ggec.iot.domain.ai.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Arrays;
import java.util.Objects;

/**
 * 标准化设备工具执行产生的多模态媒体附件（防御性拷贝二进制载荷，显式声明持久化属性）。
 */
public record AiToolMediaAttachment(
        @NonNull String mimeType,
        @NonNull byte[] bytes,
        long capturedAtMs,
        boolean persisted,
        @Nullable String caption,
        @Nullable String mediaRefId) {

    public AiToolMediaAttachment(
            @NonNull String mimeType,
            @NonNull byte[] bytes,
            long capturedAtMs,
            boolean persisted,
            @Nullable String caption) {
        this(mimeType, bytes, capturedAtMs, persisted, caption, null);
    }

    public AiToolMediaAttachment {
        mimeType = (mimeType == null || mimeType.isBlank())
                ? "application/octet-stream"
                : mimeType.trim();
        Objects.requireNonNull(bytes, "bytes");
        bytes = Arrays.copyOf(bytes, bytes.length);
        capturedAtMs = Math.max(0L, capturedAtMs);
        caption = (caption != null && !caption.isBlank()) ? caption.trim() : null;
        mediaRefId = (mediaRefId != null && !mediaRefId.isBlank()) ? mediaRefId.trim() : null;
    }

    @NonNull
    @Override
    public byte[] bytes() {
        return Arrays.copyOf(bytes, bytes.length);
    }

    /** 返回二进制载荷字节长度（零拷贝）。 */
    public int byteLength() {
        return bytes.length;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof AiToolMediaAttachment that)) {
            return false;
        }
        return capturedAtMs == that.capturedAtMs
                && persisted == that.persisted
                && Objects.equals(mimeType, that.mimeType)
                && Arrays.equals(bytes, that.bytes)
                && Objects.equals(caption, that.caption)
                && Objects.equals(mediaRefId, that.mediaRefId);
    }

    @Override
    public int hashCode() {
        int result = Objects.hash(mimeType, capturedAtMs, persisted, caption, mediaRefId);
        result = 31 * result + Arrays.hashCode(bytes);
        return result;
    }

    @NonNull
    @Override
    public String toString() {
        return "AiToolMediaAttachment[mimeType=" + mimeType
                + ", byteLength=" + bytes.length
                + ", capturedAtMs=" + capturedAtMs
                + ", persisted=" + persisted
                + ", caption=" + caption
                + ", mediaRefId=" + mediaRefId + "]";
    }
}
