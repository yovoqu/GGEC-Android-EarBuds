package com.ggec.iot.domain.ai.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;

/**
 * 标准化设备工具结构化错误契约（纯 Java 领域值对象）：
 * 明确错误码、错误分类、是否可安全重试、诊断说明与面向大模型的恢复指引。
 */
public record AiToolError(
        @NonNull String code,
        @NonNull Category category,
        boolean retryable,
        @NonNull String message,
        @Nullable String recoveryGuidance) {

    public static final String DEFAULT_CODE = "DEVICE_TOOL_ERR";

    public enum Category {
        VALIDATION,
        PRECONDITION,
        DEVICE_BUSY,
        DISCONNECTED,
        TRANSIENT,
        UNSUPPORTED,
        INTERNAL
    }

    public AiToolError {
        code = (code == null || code.isBlank()) ? DEFAULT_CODE : code.trim();
        category = category != null ? category : Category.INTERNAL;
        message = (message == null || message.isBlank()) ? code : message.trim();
        recoveryGuidance = (recoveryGuidance != null && !recoveryGuidance.isBlank())
                ? recoveryGuidance.trim()
                : null;
    }

    @NonNull
    public static AiToolError internal(@NonNull String code, @NonNull String message) {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(message, "message");
        return new AiToolError(code, Category.INTERNAL, false, message, null);
    }
}
