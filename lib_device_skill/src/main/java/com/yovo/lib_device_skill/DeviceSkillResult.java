package com.yovo.lib_device_skill;

import java.util.List;
import java.util.Objects;

/**
 * 标准化设备技能执行结果（纯值对象：结构化 JSON 数据载荷 + 不可变媒体附件清单 + 结构化错误 + 模型防幻觉指引 + 人类可读摘要）。
 */
public record DeviceSkillResult(
        boolean ok,
        String outputJson,
        List<DeviceSkillMediaAttachment> mediaAttachments,
        DeviceSkillError error,
        String modelGuidance,
        String displaySummary) {

    public DeviceSkillResult {
        mediaAttachments = mediaAttachments == null ? List.of() : List.copyOf(mediaAttachments);
        modelGuidance = modelGuidance == null ? "" : modelGuidance;
        displaySummary = displaySummary == null ? "" : displaySummary;
        if (ok) {
            outputJson = (outputJson == null || outputJson.isBlank()) ? "{}" : outputJson;
            error = null;
        } else {
            outputJson = "";
            error = error != null
                    ? error
                    : DeviceSkillError.internal(DeviceSkillError.DEFAULT_CODE, "Device skill execution failed.");
        }
    }

    public static DeviceSkillResult ok(String outputJson) {
        return ok(outputJson, "", "");
    }

    public static DeviceSkillResult ok(String outputJson, String modelGuidance, String displaySummary) {
        return new DeviceSkillResult(
                true,
                Objects.requireNonNull(outputJson, "outputJson"),
                List.of(),
                null,
                modelGuidance,
                displaySummary);
    }

    public static DeviceSkillResult okWithAttachments(
            String outputJson,
            List<DeviceSkillMediaAttachment> attachments,
            String modelGuidance,
            String displaySummary) {
        return new DeviceSkillResult(
                true,
                Objects.requireNonNull(outputJson, "outputJson"),
                Objects.requireNonNull(attachments, "attachments"),
                null,
                modelGuidance,
                displaySummary);
    }

    public static DeviceSkillResult okWithImage(String outputJson, byte[] jpegBytes, String mimeType) {
        Objects.requireNonNull(outputJson, "outputJson");
        Objects.requireNonNull(jpegBytes, "jpegBytes");
        String resolvedMime = (mimeType == null || mimeType.isBlank()) ? "image/jpeg" : mimeType;
        return okWithAttachments(
                outputJson,
                List.of(new DeviceSkillMediaAttachment(resolvedMime, jpegBytes, 0L, false, "")),
                "",
                "");
    }

    public static DeviceSkillResult error(DeviceSkillError error) {
        return new DeviceSkillResult(
                false,
                "",
                List.of(),
                Objects.requireNonNull(error, "error"),
                "",
                "");
    }

    public static DeviceSkillResult error(String errorCode, String errorMessage) {
        String code = (errorCode == null || errorCode.isBlank()) ? DeviceSkillError.DEFAULT_CODE : errorCode;
        String msg = (errorMessage == null || errorMessage.isBlank()) ? code : errorMessage;
        return error(DeviceSkillError.internal(code, msg));
    }

    public String errorCode() {
        return error != null ? error.code() : null;
    }

    public String errorMessage() {
        return error != null ? error.message() : null;
    }

    public boolean hasMedia() {
        return !mediaAttachments.isEmpty() && mediaAttachments.get(0).byteLength() > 0;
    }

    /** 返回首个媒体附件的载荷字节长度（零拷贝）。 */
    public int mediaByteLength() {
        return mediaAttachments.isEmpty() ? 0 : mediaAttachments.get(0).byteLength();
    }

    /** 返回首个媒体附件的二进制拷贝，无附件时返回 {@code null}。 */
    public byte[] mediaBytes() {
        return mediaAttachments.isEmpty() ? null : mediaAttachments.get(0).bytes();
    }

    /** 返回首个媒体附件的 MIME 类型，无附件时返回 {@code null}。 */
    public String mediaMimeType() {
        return mediaAttachments.isEmpty() ? null : mediaAttachments.get(0).mimeType();
    }

    @Override
    public String toString() {
        return "DeviceSkillResult[ok=" + ok
                + ", outputJson=" + outputJson
                + ", mediaCount=" + mediaAttachments.size()
                + ", mediaByteLength=" + mediaByteLength()
                + ", mediaMimeType=" + mediaMimeType()
                + ", error=" + error
                + ", displaySummary=" + displaySummary + "]";
    }
}
