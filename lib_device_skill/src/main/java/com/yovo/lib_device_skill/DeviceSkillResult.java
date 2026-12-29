package com.yovo.lib_device_skill;

import java.util.Arrays;
import java.util.Objects;

/**
 * 标准化设备技能执行结果（纯值对象：结构化 JSON 载荷 + 可选媒体附件 + 规范错误码）。
 */
public record DeviceSkillResult(
        boolean ok,
        String outputJson,
        byte[] mediaBytes,
        String mediaMimeType,
        String errorCode,
        String errorMessage) {

    public DeviceSkillResult {
        outputJson = outputJson == null ? "{}" : outputJson;
        if (mediaBytes != null) {
            mediaBytes = Arrays.copyOf(mediaBytes, mediaBytes.length);
        }
    }

    public static DeviceSkillResult ok(String outputJson) {
        return new DeviceSkillResult(true, Objects.requireNonNull(outputJson, "outputJson"),
                null, null, null, null);
    }

    public static DeviceSkillResult okWithImage(String outputJson, byte[] jpegBytes, String mimeType) {
        Objects.requireNonNull(outputJson, "outputJson");
        Objects.requireNonNull(jpegBytes, "jpegBytes");
        String resolvedMime = (mimeType == null || mimeType.isBlank()) ? "image/jpeg" : mimeType;
        return new DeviceSkillResult(true, outputJson, jpegBytes, resolvedMime, null, null);
    }

    public static DeviceSkillResult error(String errorCode, String errorMessage) {
        String code = (errorCode == null || errorCode.isBlank()) ? "DEVICE_SKILL_ERROR" : errorCode;
        String msg = (errorMessage == null || errorMessage.isBlank()) ? code : errorMessage;
        return new DeviceSkillResult(false, "{}", null, null, code, msg);
    }

    public boolean hasMedia() {
        return mediaBytes != null && mediaBytes.length > 0;
    }

    /** 返回媒体载荷字节长度（零拷贝）。 */
    public int mediaByteLength() {
        return mediaBytes == null ? 0 : mediaBytes.length;
    }

    @Override
    public byte[] mediaBytes() {
        return mediaBytes == null ? null : Arrays.copyOf(mediaBytes, mediaBytes.length);
    }

    @Override
    public boolean equals(Object other) {
        if (this == other) {
            return true;
        }
        if (!(other instanceof DeviceSkillResult that)) {
            return false;
        }
        return ok == that.ok
                && Objects.equals(outputJson, that.outputJson)
                && Arrays.equals(mediaBytes, that.mediaBytes)
                && Objects.equals(mediaMimeType, that.mediaMimeType)
                && Objects.equals(errorCode, that.errorCode)
                && Objects.equals(errorMessage, that.errorMessage);
    }

    @Override
    public int hashCode() {
        int result = Objects.hash(ok, outputJson, mediaMimeType, errorCode, errorMessage);
        result = 31 * result + Arrays.hashCode(mediaBytes);
        return result;
    }

    @Override
    public String toString() {
        return "DeviceSkillResult[ok=" + ok
                + ", outputJson=" + outputJson
                + ", mediaByteLength=" + mediaByteLength()
                + ", mediaMimeType=" + mediaMimeType
                + ", errorCode=" + errorCode
                + ", errorMessage=" + errorMessage + "]";
    }
}
