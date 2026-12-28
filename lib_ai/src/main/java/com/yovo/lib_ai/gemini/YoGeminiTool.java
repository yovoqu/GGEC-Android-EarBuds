package com.yovo.lib_ai.gemini;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Gemini {@code tools[].functionDeclarations[]} 中的函数声明。
 */
public final class YoGeminiTool {

    private final String name;
    @Nullable
    private final String description;
    private final JSONObject parameters;

    private YoGeminiTool(String name, @Nullable String description, JSONObject parameters) {
        this.name = name;
        this.description = description;
        this.parameters = parameters;
    }

    @NonNull
    public static YoGeminiTool function(
            @NonNull String name,
            @Nullable String description,
            @Nullable JSONObject parameters) {
        if (name.isBlank()) {
            throw new IllegalArgumentException("tool name is required");
        }
        return new YoGeminiTool(
                name.trim(),
                description == null || description.isBlank() ? null : description.trim(),
                parameters == null ? new JSONObject() : copy(parameters));
    }

    @NonNull
    public String name() {
        return name;
    }

    @Nullable
    public String description() {
        return description;
    }

    @NonNull
    public JSONObject parameters() {
        return copy(parameters);
    }

    private static JSONObject copy(JSONObject json) {
        try {
            return new JSONObject(json.toString());
        } catch (JSONException exception) {
            throw new IllegalArgumentException("Invalid JSON object", exception);
        }
    }
}
