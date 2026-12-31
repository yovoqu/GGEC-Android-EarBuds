package com.yovo.lib_device_skill;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.List;
import java.util.Objects;

/**
 * 设备技能描述元数据（封装设备简介、形态分类、使用指导与当前真实支持的标准化操作清单）。
 */
public record DeviceSkillDescriptor(
        String skillId,
        String deviceCategory,
        String displayName,
        String modelId,
        String summary,
        List<String> capabilityHighlights,
        List<String> usageGuidelines,
        List<DeviceSkillOperation> operations) {

    public DeviceSkillDescriptor {
        Objects.requireNonNull(skillId, "skillId");
        Objects.requireNonNull(deviceCategory, "deviceCategory");
        Objects.requireNonNull(displayName, "displayName");
        modelId = modelId == null ? "" : modelId;
        Objects.requireNonNull(summary, "summary");
        capabilityHighlights = List.copyOf(Objects.requireNonNull(capabilityHighlights, "capabilityHighlights"));
        usageGuidelines = List.copyOf(Objects.requireNonNull(usageGuidelines, "usageGuidelines"));
        operations = List.copyOf(Objects.requireNonNull(operations, "operations"));
        if (skillId.isBlank()) {
            throw new IllegalArgumentException("skillId must not be blank");
        }
    }

    /**
     * 计算描述符的确定性内容指纹（SHA-256 小写十六进制），覆盖全部元数据与操作定义，
     * 供宿主桥接层进行增量变更检测。
     */
    public String contentHash() {
        MessageDigest digest = sha256();
        hashString(digest, skillId);
        hashString(digest, deviceCategory);
        hashString(digest, displayName);
        hashString(digest, modelId);
        hashString(digest, summary);
        hashStringList(digest, capabilityHighlights);
        hashStringList(digest, usageGuidelines);
        hashInt(digest, operations.size());
        for (DeviceSkillOperation op : operations) {
            hashString(digest, op.name());
            hashString(digest, op.title());
            hashString(digest, op.description());
            hashString(digest, op.inputSchemaJson());
            hashString(digest, op.outputSchemaJson());
            hashString(digest, op.compactUsageHint());
            hashString(digest, op.kind().name());
            hashString(digest, op.risk().name());
            hashBoolean(digest, op.idempotent());
            hashBoolean(digest, op.requiresVision());
            hashBoolean(digest, op.retryableOnTransient());
            hashLong(digest, op.timeoutMs());
        }
        return toLowerHex(digest.digest());
    }

    private static final char[] HEX_DIGITS = "0123456789abcdef".toCharArray();

    private static String toLowerHex(byte[] bytes) {
        char[] chars = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            chars[i * 2] = HEX_DIGITS[v >>> 4];
            chars[i * 2 + 1] = HEX_DIGITS[v & 0x0F];
        }
        return new String(chars);
    }

    /** 渲染符合 agentskills.io 规范的 SKILL.md（含 YAML Frontmatter + 设备简介 + 操作指南）。 */
    public String toSkillMarkdown() {
        return DeviceSkillMarkdownRenderer.render(this);
    }

    /** 渲染适合实时通道系统提示词/资源注入的紧凑单段摘要。 */
    public String toCompactPromptSummary() {
        return DeviceSkillMarkdownRenderer.renderCompactSummary(this);
    }

    private static MessageDigest sha256() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable", ex);
        }
    }

    private static void hashStringList(MessageDigest digest, List<String> items) {
        hashInt(digest, items.size());
        for (String item : items) {
            hashString(digest, item);
        }
    }

    private static void hashString(MessageDigest digest, String value) {
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        byte[] header = (bytes.length + ":").getBytes(StandardCharsets.US_ASCII);
        digest.update(header);
        digest.update(bytes);
        digest.update((byte) '\n');
    }

    private static void hashInt(MessageDigest digest, int value) {
        hashString(digest, Integer.toString(value));
    }

    private static void hashLong(MessageDigest digest, long value) {
        hashString(digest, Long.toString(value));
    }

    private static void hashBoolean(MessageDigest digest, boolean value) {
        digest.update((byte) (value ? '1' : '0'));
        digest.update((byte) '\n');
    }
}
