package com.yovo.lib_ai.gemini;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ai.api.YoRequestOptions;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Gemini {@code generateContent} / {@code streamGenerateContent} 请求体模型。
 */
public final class YoGeminiRequest {

    private final String model;
    private final List<YoGeminiTurn> contents;
    @Nullable
    private final String systemInstruction;
    private final List<YoGeminiTool> tools;
    @Nullable
    private final JSONObject toolConfig;
    @Nullable
    private final YoGeminiThinkingConfig thinkingConfig;
    @Nullable
    private final YoGeminiResponseSchema responseSchema;
    @Nullable
    private final String cachedContent;
    @Nullable
    private final Double temperature;
    @Nullable
    private final Double topP;
    @Nullable
    private final Integer topK;
    @Nullable
    private final Integer maxOutputTokens;
    private final List<String> stopSequences;
    @Nullable
    private final YoRequestOptions requestOptions;

    private YoGeminiRequest(Builder builder) {
        this.model = builder.model;
        this.contents = List.copyOf(builder.contents);
        this.systemInstruction = builder.systemInstruction;
        this.tools = List.copyOf(builder.tools);
        this.toolConfig = builder.toolConfig == null ? null : copy(builder.toolConfig);
        this.thinkingConfig = builder.thinkingConfig;
        this.responseSchema = builder.responseSchema;
        this.cachedContent = builder.cachedContent;
        this.temperature = builder.temperature;
        this.topP = builder.topP;
        this.topK = builder.topK;
        this.maxOutputTokens = builder.maxOutputTokens;
        this.stopSequences = List.copyOf(builder.stopSequences);
        this.requestOptions = builder.requestOptions;
    }

    @NonNull
    public static Builder builder() {
        return new Builder();
    }

    @NonNull
    public String model() {
        return model;
    }

    @NonNull
    public List<YoGeminiTurn> contents() {
        return contents;
    }

    @Nullable
    public String systemInstruction() {
        return systemInstruction;
    }

    @NonNull
    public List<YoGeminiTool> tools() {
        return tools;
    }

    @Nullable
    public JSONObject toolConfig() {
        return toolConfig == null ? null : copy(toolConfig);
    }

    @Nullable
    public YoGeminiThinkingConfig thinkingConfig() {
        return thinkingConfig;
    }

    @Nullable
    public YoGeminiResponseSchema responseSchema() {
        return responseSchema;
    }

    /**
     * 显式上下文缓存资源引用，形如 {@code cachedContents/abc123}。
     */
    @Nullable
    public String cachedContent() {
        return cachedContent;
    }

    @Nullable
    public Double temperature() {
        return temperature;
    }

    @Nullable
    public Double topP() {
        return topP;
    }

    @Nullable
    public Integer topK() {
        return topK;
    }

    @Nullable
    public Integer maxOutputTokens() {
        return maxOutputTokens;
    }

    @NonNull
    public List<String> stopSequences() {
        return stopSequences;
    }

    @Nullable
    public YoRequestOptions requestOptions() {
        return requestOptions;
    }

    public static final class Builder {
        private String model;
        private final List<YoGeminiTurn> contents = new ArrayList<>();
        @Nullable
        private String systemInstruction;
        private final List<YoGeminiTool> tools = new ArrayList<>();
        @Nullable
        private JSONObject toolConfig;
        @Nullable
        private YoGeminiThinkingConfig thinkingConfig;
        @Nullable
        private YoGeminiResponseSchema responseSchema;
        @Nullable
        private String cachedContent;
        @Nullable
        private Double temperature;
        @Nullable
        private Double topP;
        @Nullable
        private Integer topK;
        @Nullable
        private Integer maxOutputTokens;
        private final List<String> stopSequences = new ArrayList<>();
        @Nullable
        private YoRequestOptions requestOptions;

        private Builder() {
        }

        @NonNull
        public Builder model(@NonNull String model) {
            if (model.isBlank()) {
                throw new IllegalArgumentException("model is required");
            }
            this.model = model.trim();
            return this;
        }

        @NonNull
        public Builder addContent(@NonNull YoGeminiTurn turn) {
            contents.add(Objects.requireNonNull(turn, "turn"));
            return this;
        }

        @NonNull
        public Builder addUserText(@NonNull String text) {
            return addContent(YoGeminiTurn.user(text));
        }

        @NonNull
        public Builder addModelText(@NonNull String text) {
            return addContent(YoGeminiTurn.model(text));
        }

        @NonNull
        public Builder systemInstruction(@Nullable String systemInstruction) {
            this.systemInstruction = systemInstruction == null || systemInstruction.isBlank()
                    ? null : systemInstruction;
            return this;
        }

        @NonNull
        public Builder addTool(@NonNull YoGeminiTool tool) {
            tools.add(Objects.requireNonNull(tool, "tool"));
            return this;
        }

        @NonNull
        public Builder tools(@Nullable List<YoGeminiTool> tools) {
            this.tools.clear();
            if (tools != null) {
                for (YoGeminiTool tool : tools) {
                    if (tool != null) {
                        this.tools.add(tool);
                    }
                }
            }
            return this;
        }

        @NonNull
        public Builder toolConfig(@Nullable JSONObject toolConfig) {
            this.toolConfig = toolConfig == null ? null : copy(toolConfig);
            return this;
        }

        @NonNull
        public Builder thinkingConfig(@Nullable YoGeminiThinkingConfig thinkingConfig) {
            this.thinkingConfig = thinkingConfig;
            return this;
        }

        @NonNull
        public Builder responseSchema(@Nullable YoGeminiResponseSchema responseSchema) {
            this.responseSchema = responseSchema;
            return this;
        }

        @NonNull
        public Builder cachedContent(@Nullable String cachedContent) {
            this.cachedContent = cachedContent == null || cachedContent.isBlank()
                    ? null : cachedContent.trim();
            return this;
        }

        @NonNull
        public Builder temperature(@Nullable Double temperature) {
            this.temperature = temperature;
            return this;
        }

        @NonNull
        public Builder topP(@Nullable Double topP) {
            this.topP = topP;
            return this;
        }

        @NonNull
        public Builder topK(@Nullable Integer topK) {
            if (topK != null && topK < 1) {
                throw new IllegalArgumentException("topK must be positive");
            }
            this.topK = topK;
            return this;
        }

        @NonNull
        public Builder maxOutputTokens(@Nullable Integer maxOutputTokens) {
            if (maxOutputTokens != null && maxOutputTokens < 1) {
                throw new IllegalArgumentException("maxOutputTokens must be positive");
            }
            this.maxOutputTokens = maxOutputTokens;
            return this;
        }

        @NonNull
        public Builder addStopSequence(@NonNull String stopSequence) {
            if (!stopSequence.isEmpty()) {
                stopSequences.add(stopSequence);
            }
            return this;
        }

        @NonNull
        public Builder requestOptions(@Nullable YoRequestOptions requestOptions) {
            this.requestOptions = requestOptions;
            return this;
        }

        @NonNull
        public YoGeminiRequest build() {
            if (model == null || model.isBlank()) {
                throw new IllegalArgumentException("model is required");
            }
            if (contents.isEmpty()) {
                throw new IllegalArgumentException("contents are required");
            }
            return new YoGeminiRequest(this);
        }
    }

    private static JSONObject copy(JSONObject json) {
        try {
            return new JSONObject(json.toString());
        } catch (JSONException exception) {
            throw new IllegalArgumentException("Invalid JSON object", exception);
        }
    }
}
