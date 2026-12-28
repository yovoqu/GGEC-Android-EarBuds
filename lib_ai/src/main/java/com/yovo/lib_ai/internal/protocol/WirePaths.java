package com.yovo.lib_ai.internal.protocol;

import androidx.annotation.NonNull;

/**
 * 标准线协议路径。只在这里定义一次。
 */
public final class WirePaths {

    public static final String CHAT_COMPLETIONS = "/v1/chat/completions";
    public static final String RESPONSES = "/v1/responses";
    public static final String MESSAGES = "/v1/messages";
    public static final String GEMINI_MODELS = "/v1beta/models";

    private WirePaths() {
    }

    @NonNull
    public static String geminiGenerateContent(@NonNull String model) {
        return GEMINI_MODELS + "/" + bareGeminiModel(model) + ":generateContent";
    }

    @NonNull
    public static String geminiStreamGenerateContent(@NonNull String model) {
        return GEMINI_MODELS + "/" + bareGeminiModel(model) + ":streamGenerateContent?alt=sse";
    }

    @NonNull
    public static String geminiEmbedContent(@NonNull String model) {
        return GEMINI_MODELS + "/" + bareGeminiModel(model) + ":embedContent";
    }

    @NonNull
    public static String geminiBatchEmbedContents(@NonNull String model) {
        return GEMINI_MODELS + "/" + bareGeminiModel(model) + ":batchEmbedContents";
    }

    @NonNull
    public static String geminiCountTokens(@NonNull String model) {
        return GEMINI_MODELS + "/" + bareGeminiModel(model) + ":countTokens";
    }

    @NonNull
    private static String bareGeminiModel(@NonNull String model) {
        String trimmed = model.trim();
        return trimmed.startsWith("models/") ? trimmed.substring("models/".length()) : trimmed;
    }
}
