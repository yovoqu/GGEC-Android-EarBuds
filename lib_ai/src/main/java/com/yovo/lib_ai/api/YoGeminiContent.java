package com.yovo.lib_ai.api;

import androidx.annotation.NonNull;

import com.yovo.lib_ai.gemini.YoGeminiRequest;
import com.yovo.lib_ai.gemini.YoGeminiResponse;
import com.yovo.lib_ai.gemini.YoGeminiStreamListener;

/**
 * Google Gemini 原生 {@code generateContent} / {@code streamGenerateContent?alt=sse} 协议接口。
 *
 * <p>一次性调用在调用线程阻塞，不要在主线程调用。流式调用在后台线程执行并通过 {@link YoGeminiStreamListener}
 * 有序派发增量与终态结果。</p>
 */
public interface YoGeminiContent {

    @NonNull
    YoGeminiResponse generate(@NonNull YoGeminiRequest request);

    @NonNull
    YoAiCall stream(@NonNull YoGeminiRequest request, @NonNull YoGeminiStreamListener listener);
}
