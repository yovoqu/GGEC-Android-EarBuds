package com.ggec.iot.domain.ai.model;

import androidx.annotation.NonNull;

import java.util.Objects;

/**
 * 设备或宿主向实时 AI 模型声明的一个 Function Calling 工具。
 *
 * @param name           工具唯一名称（如 {@code take_photo}）
 * @param description    给模型阅读的用途说明
 * @param parametersJson JSON Schema 字符串（空参数传 {@code "{\"type\":\"object\",\"properties\":{}}"}）
 */
public record AiToolSpec(@NonNull String name,
                         @NonNull String description,
                         @NonNull String parametersJson) {

    public static final String EMPTY_OBJECT_SCHEMA = "{\"type\":\"object\",\"properties\":{}}";

    public AiToolSpec {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(parametersJson, "parametersJson");
        if (name.isBlank()) {
            throw new IllegalArgumentException("tool name must not be blank");
        }
        name = name.trim();
        parametersJson = parametersJson.isBlank() ? EMPTY_OBJECT_SCHEMA : parametersJson;
    }
}
