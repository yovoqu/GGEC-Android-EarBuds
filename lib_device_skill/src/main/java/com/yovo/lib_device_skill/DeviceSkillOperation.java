package com.yovo.lib_device_skill;

import java.util.Objects;

/**
 * 单条标准化设备技能操作契约（自描述输入/输出 JSON Schema、紧凑使用约束、风险等级、重试策略与超时预算）。
 */
public record DeviceSkillOperation(
        String name,
        String title,
        String description,
        String inputSchemaJson,
        String outputSchemaJson,
        String compactUsageHint,
        DeviceSkillKind kind,
        DeviceSkillRisk risk,
        boolean idempotent,
        boolean requiresVision,
        boolean retryableOnTransient,
        long timeoutMs) {

    public static final String EMPTY_OBJECT_SCHEMA =
            "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}";

    public DeviceSkillOperation {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(description, "description");
        inputSchemaJson = (inputSchemaJson == null || inputSchemaJson.isBlank())
                ? EMPTY_OBJECT_SCHEMA : inputSchemaJson;
        outputSchemaJson = outputSchemaJson == null ? "" : outputSchemaJson.trim();
        compactUsageHint = compactUsageHint == null ? "" : compactUsageHint.trim();
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(risk, "risk");
        if (name.isBlank()) {
            throw new IllegalArgumentException("DeviceSkillOperation name must not be blank");
        }
        if (timeoutMs <= 0L) {
            timeoutMs = 10_000L;
        }
    }

    public static DeviceSkillOperation get(
            String name,
            String title,
            String description,
            String inputSchemaJson) {
        return get(name, title, description, inputSchemaJson, "", "");
    }

    public static DeviceSkillOperation get(
            String name,
            String title,
            String description,
            String inputSchemaJson,
            String outputSchemaJson,
            String compactUsageHint) {
        return new DeviceSkillOperation(
                name, title, description, inputSchemaJson, outputSchemaJson, compactUsageHint,
                DeviceSkillKind.GET, DeviceSkillRisk.READ_ONLY, true, false, true, 6_000L);
    }

    public static DeviceSkillOperation readOnly(
            String name,
            String title,
            String description,
            String inputSchemaJson,
            String outputSchemaJson,
            String compactUsageHint) {
        return get(name, title, description, inputSchemaJson, outputSchemaJson, compactUsageHint);
    }

    public static DeviceSkillOperation set(
            String name,
            String title,
            String description,
            String inputSchemaJson) {
        return set(name, title, description, inputSchemaJson, "", "");
    }

    public static DeviceSkillOperation set(
            String name,
            String title,
            String description,
            String inputSchemaJson,
            String outputSchemaJson,
            String compactUsageHint) {
        return new DeviceSkillOperation(
                name, title, description, inputSchemaJson, outputSchemaJson, compactUsageHint,
                DeviceSkillKind.SET, DeviceSkillRisk.STATE_MUTATING, true, false, false, 8_000L);
    }

    public static DeviceSkillOperation stateMutating(
            String name,
            String title,
            String description,
            String inputSchemaJson,
            String outputSchemaJson,
            String compactUsageHint) {
        return set(name, title, description, inputSchemaJson, outputSchemaJson, compactUsageHint);
    }

    public static DeviceSkillOperation action(
            String name,
            String title,
            String description,
            String inputSchemaJson) {
        return action(
                name, title, description, inputSchemaJson, "", "",
                DeviceSkillRisk.STATE_MUTATING, false, false, 10_000L);
    }

    public static DeviceSkillOperation action(
            String name,
            String title,
            String description,
            String inputSchemaJson,
            DeviceSkillRisk risk,
            boolean idempotent,
            long timeoutMs) {
        return action(
                name, title, description, inputSchemaJson, "", "",
                risk, idempotent, false, timeoutMs);
    }

    public static DeviceSkillOperation action(
            String name,
            String title,
            String description,
            String inputSchemaJson,
            String outputSchemaJson,
            String compactUsageHint,
            DeviceSkillRisk risk,
            boolean idempotent,
            boolean retryableOnTransient,
            long timeoutMs) {
        return new DeviceSkillOperation(
                name, title, description, inputSchemaJson, outputSchemaJson, compactUsageHint,
                DeviceSkillKind.ACTION, risk, idempotent, false, retryableOnTransient, timeoutMs);
    }

    public static DeviceSkillOperation mediaCapture(
            String name,
            String title,
            String description,
            String inputSchemaJson,
            boolean requiresVision,
            long timeoutMs) {
        return mediaCapture(name, title, description, inputSchemaJson, "", "", requiresVision, timeoutMs);
    }

    public static DeviceSkillOperation mediaCapture(
            String name,
            String title,
            String description,
            String inputSchemaJson,
            String outputSchemaJson,
            String compactUsageHint,
            boolean requiresVision,
            long timeoutMs) {
        return new DeviceSkillOperation(
                name, title, description, inputSchemaJson, outputSchemaJson, compactUsageHint,
                DeviceSkillKind.MEDIA_CAPTURE, DeviceSkillRisk.READ_ONLY, true, requiresVision, false, timeoutMs);
    }
}
