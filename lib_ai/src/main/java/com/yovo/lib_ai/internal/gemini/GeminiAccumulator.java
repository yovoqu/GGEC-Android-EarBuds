package com.yovo.lib_ai.internal.gemini;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.lib_ai.gemini.YoGeminiPart;
import com.yovo.lib_ai.gemini.YoGeminiResponse;
import com.yovo.lib_ai.gemini.YoGeminiUsage;

import java.util.ArrayList;
import java.util.List;

/**
 * 将 Gemini SSE 流式分片聚合为完整的 {@link YoGeminiResponse}。
 * 相邻的同类型文本/思考片段合并，非文本片段（FunctionCall / InlineData）按到达顺序完整保留。
 */
public final class GeminiAccumulator {

    @Nullable
    private String responseId;
    @Nullable
    private String modelVersion;
    @Nullable
    private String finishReason;
    @Nullable
    private YoGeminiUsage usage;
    @NonNull
    private String lastRawJson = "{}";

    private final List<YoGeminiPart> parts = new ArrayList<>();
    private final StringBuilder textBuffer = new StringBuilder();
    private final StringBuilder thoughtBuffer = new StringBuilder();
    @Nullable
    private String thoughtSignature;

    public void add(@NonNull YoGeminiResponse chunk) {
        if (chunk.responseId() != null) {
            responseId = chunk.responseId();
        }
        if (chunk.modelVersion() != null) {
            modelVersion = chunk.modelVersion();
        }
        if (chunk.finishReason() != null) {
            finishReason = chunk.finishReason();
        }
        if (chunk.usage() != null) {
            usage = chunk.usage();
        }
        lastRawJson = chunk.rawJson();

        for (YoGeminiPart part : chunk.parts()) {
            switch (part.type()) {
                case THOUGHT -> {
                    flushText();
                    if (part.text() != null) {
                        thoughtBuffer.append(part.text());
                    }
                    if (part.thoughtSignature() != null) {
                        thoughtSignature = part.thoughtSignature();
                    }
                }
                case TEXT -> {
                    flushThought();
                    if (part.text() != null) {
                        textBuffer.append(part.text());
                    }
                }
                case INLINE_DATA, FUNCTION_CALL, FUNCTION_RESPONSE -> {
                    flushThought();
                    flushText();
                    parts.add(part);
                }
            }
        }
    }

    @NonNull
    public YoGeminiResponse toResponse() {
        flushThought();
        flushText();
        return new YoGeminiResponse(
                responseId,
                modelVersion,
                finishReason,
                List.copyOf(parts),
                usage,
                lastRawJson);
    }

    private void flushThought() {
        if (thoughtBuffer.length() > 0 || thoughtSignature != null) {
            parts.add(YoGeminiPart.thought(thoughtBuffer.toString(), thoughtSignature));
            thoughtBuffer.setLength(0);
            thoughtSignature = null;
        }
    }

    private void flushText() {
        if (textBuffer.length() > 0) {
            parts.add(YoGeminiPart.text(textBuffer.toString()));
            textBuffer.setLength(0);
        }
    }
}
