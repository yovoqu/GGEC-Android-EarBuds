package com.yovo.biz_agent.internal.port;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;

import java.util.concurrent.CompletableFuture;

/** 纯 Java 精确 Token 计数端口（可选对接远端 Anthropic/OpenAI/Gemini count_tokens API）。 */
public interface TokenCounterPort {

    @NonNull
    CompletableFuture<Integer> countTokens(
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull ModelGatewayPort.ChatRequest request);
}
