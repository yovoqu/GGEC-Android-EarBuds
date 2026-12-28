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

    @Override
    public byte[] mediaBytes() {
        return mediaBytes == null ? null : Arrays.copyOf(mediaBytes, mediaBytes.length);
    }
}
