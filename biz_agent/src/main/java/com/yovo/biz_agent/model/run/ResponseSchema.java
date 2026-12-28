package com.yovo.biz_agent.model.run;

import androidx.annotation.NonNull;

import java.util.Objects;

/**
 * 公开领域层的结构化输出 JSON Schema 约束声明。
 */
public record ResponseSchema(
        @NonNull String name,
        @NonNull String jsonSchema,
        boolean strict) {

    public ResponseSchema {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(jsonSchema, "jsonSchema");
        if (name.isBlank()) {
            throw new IllegalArgumentException("name must not be blank");
        }
        if (jsonSchema.isBlank()) {
            throw new IllegalArgumentException("jsonSchema must not be blank");
        }
    }
}
