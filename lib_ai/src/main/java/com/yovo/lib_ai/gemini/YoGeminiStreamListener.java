package com.yovo.lib_ai.gemini;

import androidx.annotation.NonNull;

import com.yovo.lib_ai.error.YoAiException;

/**
 * Gemini {@code streamGenerateContent?alt=sse} 流式回调监听器。
 */
public interface YoGeminiStreamListener {

    default void onChunk(@NonNull YoGeminiResponse chunk) {
    }

    default void onTextDelta(@NonNull String delta) {
    }

    default void onThoughtDelta(@NonNull String delta) {
    }

    default void onFunctionCall(@NonNull YoGeminiPart functionCall) {
    }

    void onComplete(@NonNull YoGeminiResponse response);

    void onFailure(@NonNull YoAiException error);
}
