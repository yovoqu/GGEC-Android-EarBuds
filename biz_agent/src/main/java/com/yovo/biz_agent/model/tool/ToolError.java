package com.yovo.biz_agent.model.tool;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Locale;
import java.util.Objects;

/**
 * 结构化工具错误契约（区分可重试瞬态故障、熔断触发条件与业务前置条件错误）：
 * <ul>
 *   <li>{@link Category#VALIDATION}、{@link Category#PRECONDITION}、{@link Category#DEVICE_BUSY}、
 *       {@link Category#DISCONNECTED}、{@link Category#POLICY} 默认 {@code retryable = false, tripsCircuitBreaker = false}；</li>
 *   <li>仅 {@link Category#TRANSIENT} 与 {@link Category#INTERNAL} 基础设施故障默认触发熔断器计次。</li>
 * </ul>
 */
public record ToolError(
        @NonNull String code,
        @NonNull Category category,
        boolean retryable,
        boolean tripsCircuitBreaker,
        @NonNull String message,
        @Nullable String recoveryGuidance,
        @Nullable String detailsJson) {

    public enum Category {
        VALIDATION,
        PRECONDITION,
        DEVICE_BUSY,
        DISCONNECTED,
        TRANSIENT,
        POLICY,
        INTERNAL
    }

    public ToolError {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(message, "message");
        if (code.isBlank()) {
            throw new IllegalArgumentException("ToolError code must not be blank");
        }
    }

    @NonNull
    public ToolError withMessage(@NonNull String nextMessage) {
        return new ToolError(
                code,
                category,
                retryable,
                tripsCircuitBreaker,
                Objects.requireNonNull(nextMessage, "nextMessage"),
                recoveryGuidance,
                detailsJson);
    }

    @NonNull
    public ToolError withRecoveryGuidance(@Nullable String nextGuidance) {
        return new ToolError(
                code,
                category,
                retryable,
                tripsCircuitBreaker,
                message,
                nextGuidance,
                detailsJson);
    }

    @NonNull
    public static ToolError validation(@NonNull String code, @NonNull String message) {
        return validation(code, message, null, null);
    }

    @NonNull
    public static ToolError validation(
            @NonNull String code,
            @NonNull String message,
            @Nullable String recoveryGuidance,
            @Nullable String detailsJson) {
        return new ToolError(code, Category.VALIDATION, false, false, message, recoveryGuidance, detailsJson);
    }

    @NonNull
    public static ToolError precondition(@NonNull String code, @NonNull String message) {
        return precondition(code, message, null, null);
    }

    @NonNull
    public static ToolError precondition(
            @NonNull String code,
            @NonNull String message,
            @Nullable String recoveryGuidance) {
        return precondition(code, message, recoveryGuidance, null);
    }

    @NonNull
    public static ToolError precondition(
            @NonNull String code,
            @NonNull String message,
            @Nullable String recoveryGuidance,
            @Nullable String detailsJson) {
        return new ToolError(code, Category.PRECONDITION, false, false, message, recoveryGuidance, detailsJson);
    }

    @NonNull
    public static ToolError deviceBusy(@NonNull String code, @NonNull String message) {
        return deviceBusy(code, message, null, null);
    }

    @NonNull
    public static ToolError deviceBusy(
            @NonNull String code,
            @NonNull String message,
            @Nullable String recoveryGuidance) {
        return deviceBusy(code, message, recoveryGuidance, null);
    }

    @NonNull
    public static ToolError deviceBusy(
            @NonNull String code,
            @NonNull String message,
            @Nullable String recoveryGuidance,
            @Nullable String detailsJson) {
        return new ToolError(code, Category.DEVICE_BUSY, false, false, message, recoveryGuidance, detailsJson);
    }

    @NonNull
    public static ToolError disconnected(@NonNull String code, @NonNull String message) {
        return disconnected(code, message, null, null);
    }

    @NonNull
    public static ToolError disconnected(
            @NonNull String code,
            @NonNull String message,
            @Nullable String recoveryGuidance) {
        return disconnected(code, message, recoveryGuidance, null);
    }

    @NonNull
    public static ToolError disconnected(
            @NonNull String code,
            @NonNull String message,
            @Nullable String recoveryGuidance,
            @Nullable String detailsJson) {
        return new ToolError(code, Category.DISCONNECTED, false, false, message, recoveryGuidance, detailsJson);
    }

    @NonNull
    public static ToolError transientFailure(@NonNull String code, @NonNull String message) {
        return transientFailure(code, message, null, null);
    }

    @NonNull
    public static ToolError transientFailure(
            @NonNull String code,
            @NonNull String message,
            @Nullable String recoveryGuidance) {
        return transientFailure(code, message, recoveryGuidance, null);
    }

    @NonNull
    public static ToolError transientFailure(
            @NonNull String code,
            @NonNull String message,
            @Nullable String recoveryGuidance,
            @Nullable String detailsJson) {
        return new ToolError(code, Category.TRANSIENT, true, true, message, recoveryGuidance, detailsJson);
    }

    @NonNull
    public static ToolError policyDenied(@NonNull String code, @NonNull String message) {
        return policyDenied(code, message, null, null);
    }

    @NonNull
    public static ToolError policyDenied(
            @NonNull String code,
            @NonNull String message,
            @Nullable String recoveryGuidance) {
        return policyDenied(code, message, recoveryGuidance, null);
    }

    @NonNull
    public static ToolError policyDenied(
            @NonNull String code,
            @NonNull String message,
            @Nullable String recoveryGuidance,
            @Nullable String detailsJson) {
        return new ToolError(code, Category.POLICY, false, false, message, recoveryGuidance, detailsJson);
    }

    @NonNull
    public static ToolError internal(@NonNull String code, @NonNull String message) {
        return internal(code, message, null, null);
    }

    @NonNull
    public static ToolError internal(
            @NonNull String code,
            @NonNull String message,
            @Nullable String recoveryGuidance) {
        return internal(code, message, recoveryGuidance, null);
    }

    @NonNull
    public static ToolError internal(
            @NonNull String code,
            @NonNull String message,
            @Nullable String recoveryGuidance,
            @Nullable String detailsJson) {
        return new ToolError(code, Category.INTERNAL, false, true, message, recoveryGuidance, detailsJson);
    }

    /** 将旧式二元 (errorCode, message) 失败安全映射为结构化 {@link ToolError}。 */
    @NonNull
    public static ToolError fromLegacy(@NonNull String errorCode, @NonNull String message) {
        Objects.requireNonNull(errorCode, "errorCode");
        Objects.requireNonNull(message, "message");
        String safeCode = errorCode.isBlank() ? "TOOL_ERROR" : errorCode.trim();
        String upper = safeCode.toUpperCase(Locale.ROOT);
        if (upper.contains("INVALID_ARG")
                || upper.contains("SCHEMA")
                || upper.contains("VALIDATION")
                || upper.contains("BAD_REQUEST")) {
            return validation(safeCode, message);
        }
        if (upper.contains("POLICY")
                || upper.contains("DENIED")
                || upper.contains("FORBIDDEN")
                || upper.contains("REJECTED")
                || upper.contains("GUARDRAIL")
                || upper.contains("UNAUTHORIZED")
                || upper.contains("GLOBAL_DISABLED")
                || upper.contains("HITL_")) {
            return policyDenied(safeCode, message);
        }
        if (upper.contains("DISCONNECT")
                || upper.contains("NOT_CONNECTED")
                || upper.contains("OFFLINE")
                || upper.contains("NO_DEVICE")) {
            return disconnected(safeCode, message);
        }
        if (upper.contains("BUSY")
                || upper.contains("IN_USE")
                || upper.contains("CONFLICT")) {
            return deviceBusy(safeCode, message);
        }
        if (upper.contains("PRECONDITION")
                || upper.contains("COVERED")
                || upper.contains("UNSUPPORTED")
                || upper.contains("NOT_FOUND")
                || upper.contains("NOT_ACTIVATED")
                || upper.contains("CANCELLED")) {
            return precondition(safeCode, message);
        }
        if (upper.contains("TIMEOUT")
                || upper.contains("TRANSIENT")
                || upper.contains("NETWORK")
                || upper.contains("RETRY")
                || upper.contains("UNAVAILABLE")
                || upper.contains("RATE_LIMIT")) {
            return transientFailure(safeCode, message);
        }
        return internal(safeCode, message);
    }
}
