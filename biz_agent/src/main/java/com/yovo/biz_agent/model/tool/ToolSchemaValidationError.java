package com.yovo.biz_agent.model.tool;

import androidx.annotation.NonNull;

import java.util.Objects;

/**
 * JSON Schema 参数校验失败的字段级结构化错误项（供 LLM 自纠正重试）。
 */
public record ToolSchemaValidationError(
        @NonNull String path,
        @NonNull String expected,
        @NonNull String actual,
        @NonNull String message) {

    public ToolSchemaValidationError {
        Objects.requireNonNull(path, "path");
        Objects.requireNonNull(expected, "expected");
        Objects.requireNonNull(actual, "actual");
        Objects.requireNonNull(message, "message");
    }
}
