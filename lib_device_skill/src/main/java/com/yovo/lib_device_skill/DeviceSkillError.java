package com.yovo.lib_device_skill;

/**
 * 标准化设备技能结构化错误对象：明确错误码、错误分类、是否可安全重试、诊断说明与面向大模型的恢复指引。
 */
public record DeviceSkillError(
        String code,
        DeviceSkillErrorCategory category,
        boolean retryable,
        String message,
        String recoveryGuidance) {

    public static final String DEFAULT_CODE = "FAILED";

    public DeviceSkillError {
        code = (code == null || code.isBlank()) ? DEFAULT_CODE : code.trim();
        category = category == null ? DeviceSkillErrorCategory.INTERNAL : category;
        message = message == null ? "" : message;
        recoveryGuidance = recoveryGuidance == null ? "" : recoveryGuidance;
    }

    public static DeviceSkillError precondition(String code, String message, String recoveryGuidance) {
        return new DeviceSkillError(code, DeviceSkillErrorCategory.PRECONDITION, false, message, recoveryGuidance);
    }

    public static DeviceSkillError deviceBusy(String code, String message, String recoveryGuidance) {
        return new DeviceSkillError(code, DeviceSkillErrorCategory.DEVICE_BUSY, false, message, recoveryGuidance);
    }

    public static DeviceSkillError disconnected(String message, String recoveryGuidance) {
        return disconnected("DEVICE_NOT_CONNECTED", message, recoveryGuidance);
    }

    public static DeviceSkillError disconnected(String code, String message, String recoveryGuidance) {
        return new DeviceSkillError(code, DeviceSkillErrorCategory.DISCONNECTED, false, message, recoveryGuidance);
    }

    public static DeviceSkillError validation(String message) {
        return validation(
                "INVALID_ARGUMENTS",
                message,
                "Check the arguments against the declared input schema and correct them.");
    }

    public static DeviceSkillError validation(String code, String message, String recoveryGuidance) {
        return new DeviceSkillError(code, DeviceSkillErrorCategory.VALIDATION, false, message, recoveryGuidance);
    }

    public static DeviceSkillError transientError(String code, String message, String recoveryGuidance) {
        return transientError(code, true, message, recoveryGuidance);
    }

    public static DeviceSkillError transientError(
            String code,
            boolean retryable,
            String message,
            String recoveryGuidance) {
        return new DeviceSkillError(code, DeviceSkillErrorCategory.TRANSIENT, retryable, message, recoveryGuidance);
    }

    public static DeviceSkillError unsupported(String message) {
        return unsupported(
                "UNSUPPORTED_OPERATION",
                message,
                "Do not retry this operation; inform the user that this device does not support it.");
    }

    public static DeviceSkillError unsupported(String code, String message, String recoveryGuidance) {
        return new DeviceSkillError(code, DeviceSkillErrorCategory.UNSUPPORTED, false, message, recoveryGuidance);
    }

    public static DeviceSkillError internal(String code, String message) {
        return internal(code, message, "");
    }

    public static DeviceSkillError internal(String code, String message, String recoveryGuidance) {
        return new DeviceSkillError(code, DeviceSkillErrorCategory.INTERNAL, false, message, recoveryGuidance);
    }
}
