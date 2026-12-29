package com.yovo.lib_device_skill;

import java.util.Objects;

/**
 * 单条标准化设备技能操作契约（自描述输入 JSON Schema、风险等级、能力类别与超时预算）。
 */
public record DeviceSkillOperation(
        String name,
        String title,
        String description,
        String inputSchemaJson,
        DeviceSkillKind kind,
        DeviceSkillRisk risk,
        boolean idempotent,
        boolean requiresVision,
        long timeoutMs) {

    public static final String EMPTY_OBJECT_SCHEMA =
            "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}";

    public DeviceSkillOperation {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(description, "description");
        inputSchemaJson = (inputSchemaJson == null || inputSchemaJson.isBlank())
                ? EMPTY_OBJECT_SCHEMA : inputSchemaJson;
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
        return new DeviceSkillOperation(
                name, title, description, inputSchemaJson,
                DeviceSkillKind.GET, DeviceSkillRisk.READ_ONLY, true, false, 6_000L);
    }

    public static DeviceSkillOperation set(
            String name,
            String title,
            String description,
            String inputSchemaJson) {
        return new DeviceSkillOperation(
                name, title, description, inputSchemaJson,
                DeviceSkillKind.SET, DeviceSkillRisk.STATE_MUTATING, true, false, 8_000L);
    }

    public static DeviceSkillOperation action(
            String name,
            String title,
            String description,
            String inputSchemaJson) {
        return action(
                name, title, description, inputSchemaJson,
                DeviceSkillRisk.STATE_MUTATING, false, 10_000L);
    }

    public static DeviceSkillOperation action(
            String name,
            String title,
            String description,
            String inputSchemaJson,
            DeviceSkillRisk risk,
            boolean idempotent,
            long timeoutMs) {
        return new DeviceSkillOperation(
                name, title, description, inputSchemaJson,
                DeviceSkillKind.ACTION, risk, idempotent, false, timeoutMs);
    }

    public static DeviceSkillOperation mediaCapture(
            String name,
            String title,
            String description,
            String inputSchemaJson,
            boolean requiresVision,
            long timeoutMs) {
        return new DeviceSkillOperation(
                name, title, description, inputSchemaJson,
                DeviceSkillKind.MEDIA_CAPTURE, DeviceSkillRisk.READ_ONLY, true, requiresVision, timeoutMs);
    }
}
