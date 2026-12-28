package com.yovo.lib_ai.internal.completion;

import androidx.annotation.NonNull;

import com.yovo.lib_ai.api.YoAiCall;
import com.yovo.lib_ai.api.YoGeminiContent;
import com.yovo.lib_ai.api.YoProtocol;
import com.yovo.lib_ai.completion.YoCompletionEvent;
import com.yovo.lib_ai.completion.YoCompletionListener;
import com.yovo.lib_ai.completion.YoCompletionRequest;
import com.yovo.lib_ai.completion.YoCompletionResult;
import com.yovo.lib_ai.completion.YoCompletionTurn;
import com.yovo.lib_ai.completion.YoCompletionUsage;
import com.yovo.lib_ai.completion.YoFinishReason;
import com.yovo.lib_ai.error.YoAiException;
import com.yovo.lib_ai.gemini.YoGeminiRequest;
import com.yovo.lib_ai.gemini.YoGeminiResponse;
import com.yovo.lib_ai.gemini.YoGeminiStreamListener;
import com.yovo.lib_ai.gemini.YoGeminiTurn;
import com.yovo.lib_ai.gemini.YoGeminiUsage;

/**
 * 统一补全门面到 Google Gemini {@code generateContent} / {@code streamGenerateContent} 的适配器。
 */
final class GeminiCompletionAdapter implements CompletionAdapter {

    private final YoGeminiContent gemini;

    GeminiCompletionAdapter(YoGeminiContent gemini) {
        this.gemini = gemini;
    }

    @Override
    public YoCompletionResult complete(YoCompletionRequest request) {
        return toResult(gemini.generate(toRequest(request)));
    }

    @Override
    public YoAiCall stream(YoCompletionRequest request, YoCompletionListener listener) {
        return gemini.stream(toRequest(request), new YoGeminiStreamListener() {
            @Override
            public void onTextDelta(@NonNull String delta) {
                listener.onEvent(YoCompletionEvent.text(delta));
            }

            @Override
            public void onThoughtDelta(@NonNull String delta) {
                listener.onEvent(YoCompletionEvent.reasoning(delta));
            }

            @Override
            public void onComplete(@NonNull YoGeminiResponse response) {
                listener.onComplete(toResult(response));
            }

            @Override
            public void onFailure(@NonNull YoAiException error) {
                listener.onFailure(error);
            }
        });
    }

    static YoGeminiRequest toRequest(YoCompletionRequest request) {
        YoGeminiRequest.Builder builder = YoGeminiRequest.builder()
                .model(request.model())
                .systemInstruction(request.system());
        for (YoCompletionTurn turn : request.turns()) {
            builder.addContent(turn.role() == YoCompletionTurn.Role.USER
                    ? YoGeminiTurn.user(turn.text())
                    : YoGeminiTurn.model(turn.text()));
        }
        if (request.temperature() != null) {
            builder.temperature(request.temperature());
        }
        if (request.topP() != null) {
            builder.topP(request.topP());
        }
        if (request.maxOutputTokens() != null) {
            builder.maxOutputTokens(request.maxOutputTokens());
        }
        return builder.build();
    }

    private static YoCompletionResult toResult(YoGeminiResponse response) {
        YoGeminiUsage usage = response.usage();
        return new YoCompletionResult(
                YoProtocol.GEMINI_GENERATE_CONTENT,
                response.text(),
                response.thoughtText(),
                YoFinishReason.fromGemini(response.finishReason()),
                usage == null ? null : new YoCompletionUsage(
                        usage.promptTokenCount(),
                        usage.candidatesTokenCount(),
                        usage.totalTokenCount(),
                        usage.cachedContentTokenCount(),
                        null,
                        null),
                response.modelVersion(),
                response.responseId());
    }
}
