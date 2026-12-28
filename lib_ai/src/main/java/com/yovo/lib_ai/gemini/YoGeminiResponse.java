package com.yovo.lib_ai.gemini;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Gemini {@code generateContent} / {@code streamGenerateContent} 响应或单个流式片段。
 */
public final class YoGeminiResponse {

    @Nullable
    private final String responseId;
    @Nullable
    private final String modelVersion;
    @Nullable
    private final String finishReason;
    private final List<YoGeminiPart> parts;
    @Nullable
    private final YoGeminiUsage usage;
    private final String rawJson;

    public YoGeminiResponse(
            @Nullable String responseId,
            @Nullable String modelVersion,
            @Nullable String finishReason,
            @NonNull List<YoGeminiPart> parts,
            @Nullable YoGeminiUsage usage,
            @NonNull String rawJson) {
        this.responseId = responseId;
        this.modelVersion = modelVersion;
        this.finishReason = finishReason;
        this.parts = List.copyOf(Objects.requireNonNull(parts, "parts"));
        this.usage = usage;
        this.rawJson = Objects.requireNonNull(rawJson, "rawJson");
    }

    @Nullable
    public String responseId() {
        return responseId;
    }

    @Nullable
    public String modelVersion() {
        return modelVersion;
    }

    @Nullable
    public String finishReason() {
        return finishReason;
    }

    @NonNull
    public List<YoGeminiPart> parts() {
        return parts;
    }

    @Nullable
    public YoGeminiUsage usage() {
        return usage;
    }

    @NonNull
    public String rawJson() {
        return rawJson;
    }

    /** 拼接全部非思考文本片段。 */
    @NonNull
    public String text() {
        StringBuilder out = new StringBuilder();
        for (YoGeminiPart part : parts) {
            if (part.type() == YoGeminiPart.Type.TEXT && part.text() != null) {
                out.append(part.text());
            }
        }
        return out.toString();
    }

    /** 拼接全部思考文本片段。 */
    @NonNull
    public String thoughtText() {
        StringBuilder out = new StringBuilder();
        for (YoGeminiPart part : parts) {
            if (part.type() == YoGeminiPart.Type.THOUGHT && part.text() != null) {
                out.append(part.text());
            }
        }
        return out.toString();
    }

    /** 提取全部函数调用片段。 */
    @NonNull
    public List<YoGeminiPart> functionCalls() {
        List<YoGeminiPart> calls = new ArrayList<>();
        for (YoGeminiPart part : parts) {
            if (part.type() == YoGeminiPart.Type.FUNCTION_CALL) {
                calls.add(part);
            }
        }
        return List.copyOf(calls);
    }
}
