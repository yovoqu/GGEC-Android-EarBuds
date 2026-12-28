package com.yovo.biz_agent.internal.android.model;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.TokenCounterPort;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * {@link TokenCounterPort} 适配器：委托 {@link ModelGatewayPort#countTokens} 调用远端精确计数端点。
 */
public final class GatewayTokenCounterAdapter implements TokenCounterPort {

    private final ModelGatewayPort modelGateway;

    public GatewayTokenCounterAdapter(@NonNull ModelGatewayPort modelGateway) {
        this.modelGateway = Objects.requireNonNull(modelGateway, "modelGateway");
    }

    @NonNull
    @Override
    public CompletableFuture<Integer> countTokens(
            @NonNull ResolvedModelEndpoint endpoint,
            @NonNull ModelGatewayPort.ChatRequest request) {
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(request, "request");
        CompletableFuture<Integer> future = new CompletableFuture<>();
        modelGateway.countTokens(
                endpoint,
                request,
                future::complete,
                error -> {
                    String message = error.detail() != null && !error.detail().isBlank()
                            ? error.code() + ": " + error.detail()
                            : error.code();
                    future.completeExceptionally(new IllegalStateException(message));
                });
        return future;
    }
}
