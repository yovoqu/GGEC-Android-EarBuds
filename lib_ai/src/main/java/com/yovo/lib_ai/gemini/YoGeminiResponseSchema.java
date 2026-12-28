package com.yovo.lib_ai.gemini;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.Objects;

/**
 * Gemini 结构化输出约束，对应 {@code generationConfig.responseMimeType} 与 {@code responseSchema}。
 */
public final class YoGeminiResponseSchema {

    public static final String MIME_JSON = "application/json";

    private final String mimeType;
    @Nullable
    private final JSONObject schema;

    private YoGeminiResponseSchema(String mimeType, @Nullable JSONObject schema) {
        this.mimeType = mimeType;
        this.schema = schema;
    }

    @NonNull
    public static YoGeminiResponseSchema jsonSchema(@NonNull JSONObject schema) {
        Objects.requireNonNull(schema, "schema");
        return new YoGeminiResponseSchema(MIME_JSON, copy(schema));
    }

    @NonNull
    public static YoGeminiResponseSchema jsonObject() {
        return new YoGeminiResponseSchema(MIME_JSON, null);
    }

    @NonNull
    public static YoGeminiResponseSchema of(@NonNull String mimeType, @Nullable JSONObject schema) {
        if (mimeType.isBlank()) {
            throw new IllegalArgumentException("mimeType is required");
        }
        return new YoGeminiResponseSchema(mimeType.trim(), schema == null ? null : copy(schema));
    }

    @NonNull
    public String mimeType() {
        return mimeType;
    }

    @Nullable
    public JSONObject schema() {
        return schema == null ? null : copy(schema);
    }

    private static JSONObject copy(JSONObject json) {
        try {
            return new JSONObject(json.toString());
        } catch (JSONException exception) {
            throw new IllegalArgumentException("Invalid JSON object", exception);
        }
    }
}
