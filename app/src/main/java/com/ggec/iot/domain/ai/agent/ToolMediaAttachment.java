package com.ggec.iot.domain.ai.agent;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Arrays;
import java.util.Objects;

/**
 * 统一工具执行轨迹上挂载的多模态媒体附件视图（如设备拍照结果、历史归档图片元信息等）。
 * <ul>
 *   <li>当 {@link #bytes} 非空时，UI 卡片直接渲染缩略图；</li>
 *   <li>当历史会话重新加载仅剩图片元信息引用（{@code bytes == null}）时，仍完整保留该附件记录与已完成工具步骤，绝不丢弃。</li>
 * </ul>
 */
public record ToolMediaAttachment(
        @NonNull String attachmentId,
        @NonNull String mimeType,
        @Nullable byte[] bytes,
        long sizeBytes,
        long capturedAtMs) {

    public ToolMediaAttachment {
        Objects.requireNonNull(attachmentId, "attachmentId");
        attachmentId = attachmentId.trim();
        mimeType = (mimeType == null || mimeType.isBlank()) ? "image/jpeg" : mimeType.trim();
        bytes = (bytes != null && bytes.length > 0) ? Arrays.copyOf(bytes, bytes.length) : null;
        sizeBytes = bytes != null ? bytes.length : Math.max(0L, sizeBytes);
        capturedAtMs = Math.max(0L, capturedAtMs);
    }

    @Nullable
    @Override
    public byte[] bytes() {
        return bytes == null ? null : Arrays.copyOf(bytes, bytes.length);
    }

    public boolean hasBytes() {
        return bytes != null && bytes.length > 0;
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof ToolMediaAttachment that)) {
            return false;
        }
        return sizeBytes == that.sizeBytes
                && capturedAtMs == that.capturedAtMs
                && attachmentId.equals(that.attachmentId)
                && mimeType.equals(that.mimeType)
                && (this.bytes == that.bytes || Arrays.equals(this.bytes, that.bytes));
    }

    @Override
    public int hashCode() {
        int result = Objects.hash(attachmentId, mimeType, sizeBytes, capturedAtMs);
        result = 31 * result + Arrays.hashCode(bytes);
        return result;
    }

    @NonNull
    @Override
    public String toString() {
        return "ToolMediaAttachment[attachmentId=" + attachmentId
                + ", mimeType=" + mimeType
                + ", hasBytes=" + hasBytes()
                + ", sizeBytes=" + sizeBytes
                + ", capturedAtMs=" + capturedAtMs + "]";
    }
}
