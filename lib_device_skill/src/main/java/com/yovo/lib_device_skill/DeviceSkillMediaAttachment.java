package com.yovo.lib_device_skill;

import androidx.annotation.Nullable;

import java.util.Arrays;
import java.util.Objects;

/**
 * 标准化设备技能多模态媒体附件（防御性拷贝二进制载荷，显式声明是否持久化保存与结构化引用 ID）。
 */
public record DeviceSkillMediaAttachment(
        String mimeType,
        byte[] bytes,
        long capturedAtMs,
        boolean persisted,
        String caption,
        @Nullable String mediaRefId) {

    public DeviceSkillMediaAttachment {
        mimeType = (mimeType == null || mimeType.isBlank()) ? "application/octet-stream" : mimeType.trim();
        Objects.requireNonNull(bytes, "bytes");
        bytes = Arrays.copyOf(bytes, bytes.length);
        caption = caption == null ? "" : caption;
        mediaRefId = (mediaRefId == null || mediaRefId.isBlank()) ? null : mediaRefId.trim();
    }

    /** 向后兼容 5 参数构造器：不携带结构化 {@code mediaRefId}。 */
    public DeviceSkillMediaAttachment(
            String mimeType,
            byte[] bytes,
            long capturedAtMs,
            boolean persisted,
            String caption) {
        this(mimeType, bytes, capturedAtMs, persisted, caption, null);
    }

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
        if (!(other instanceof DeviceSkillMediaAttachment that)) {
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

    @Override
    public String toString() {
        return "DeviceSkillMediaAttachment[mimeType=" + mimeType
                + ", byteLength=" + bytes.length
                + ", capturedAtMs=" + capturedAtMs
                + ", persisted=" + persisted
                + ", caption=" + caption
                + ", mediaRefId=" + mediaRefId + "]";
    }
}
