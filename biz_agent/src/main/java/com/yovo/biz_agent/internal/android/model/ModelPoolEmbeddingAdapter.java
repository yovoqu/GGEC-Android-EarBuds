package com.yovo.biz_agent.internal.android.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.internal.kernel.model.ModelRouter;
import com.yovo.biz_agent.internal.port.EmbeddingPort;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelDescriptor;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ModelRequirement;
import com.yovo.biz_agent.model.model.ModelResolution;
import com.yovo.biz_agent.model.model.ModelTier;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/**
 * {@link EmbeddingPort} 适配器：通过 {@link ModelRouter} / {@link ModelPoolPort}
 * 解析具备 {@link ModelCapability#EMBEDDING} 能力的端点，并委托 {@link ModelGatewayPort#embed} 完成批量向量化。
 */
public final class ModelPoolEmbeddingAdapter implements EmbeddingPort {

    private static final String EMBEDDING_AGENT_ID = "system.embedding";
    private static final ModelRequirement EMBEDDING_REQUIREMENT = new ModelRequirement(
            ModelCapabilitySlot.DEFAULT_EMBEDDING,
            Set.of(ModelCapability.EMBEDDING),
            Set.of(),
            ModelTier.FAST,
            0);

    @Nullable
    private final ModelRouter modelRouter;
    private final Supplier<ResolvedModelEndpoint> endpointResolver;
    private final ModelGatewayPort modelGateway;

    @Nullable
    private volatile String lastModelId;
    private volatile int lastDimensions;

    public ModelPoolEmbeddingAdapter(
            @NonNull ModelRouter modelRouter,
            @NonNull ModelGatewayPort modelGateway) {
        this.modelRouter = Objects.requireNonNull(modelRouter, "modelRouter");
        this.modelGateway = Objects.requireNonNull(modelGateway, "modelGateway");
        this.endpointResolver = () -> {
            ModelResolution resolution = modelRouter.resolve(EMBEDDING_AGENT_ID, EMBEDDING_REQUIREMENT, null);
            if (resolution instanceof ModelResolution.Resolved resolved) {
                return resolved.endpoint();
            }
            return null;
        };
    }

    public ModelPoolEmbeddingAdapter(
            @NonNull ModelPoolPort modelPool,
            @NonNull ModelGatewayPort modelGateway) {
        Objects.requireNonNull(modelPool, "modelPool");
        this.modelRouter = null;
        this.modelGateway = Objects.requireNonNull(modelGateway, "modelGateway");
        this.endpointResolver = () -> resolveDirectly(modelPool);
    }

    @Override
    public boolean isAvailable() {
        ResolvedModelEndpoint endpoint = endpointResolver.get();
        if (endpoint != null) {
            lastModelId = endpoint.descriptor().ref().modelId();
            return true;
        }
        return false;
    }

    @Nullable
    @Override
    public String activeModelId() {
        ResolvedModelEndpoint endpoint = endpointResolver.get();
        if (endpoint != null) {
            String modelId = endpoint.descriptor().ref().modelId();
            lastModelId = modelId;
            return modelId;
        }
        return lastModelId;
    }

    @Override
    public int dimensions() {
        return lastDimensions;
    }

    @NonNull
    @Override
    public CompletableFuture<List<float[]>> embedBatch(@NonNull List<String> texts) {
        Objects.requireNonNull(texts, "texts");
        if (texts.isEmpty()) {
            return CompletableFuture.completedFuture(List.of());
        }
        ResolvedModelEndpoint endpoint = endpointResolver.get();
        if (endpoint == null) {
            CompletableFuture<List<float[]>> failed = new CompletableFuture<>();
            failed.completeExceptionally(new IllegalStateException("No configured embedding model available"));
            return failed;
        }
        lastModelId = endpoint.descriptor().ref().modelId();
        CompletableFuture<List<float[]>> future = new CompletableFuture<>();
        modelGateway.embed(
                endpoint,
                texts,
                vectors -> {
                    if (!vectors.isEmpty() && vectors.get(0).length > 0) {
                        lastDimensions = vectors.get(0).length;
                    }
                    if (modelRouter != null) {
                        modelRouter.recordSuccess(endpoint.descriptor().ref());
                    }
                    future.complete(vectors);
                },
                error -> {
                    if (modelRouter != null && error.retryable()) {
                        modelRouter.recordFailure(endpoint.descriptor().ref());
                    }
                    String message = error.detail() != null && !error.detail().isBlank()
                            ? error.code() + ": " + error.detail()
                            : error.code();
                    future.completeExceptionally(new IllegalStateException(message));
                });
        return future;
    }

    @Nullable
    private static ResolvedModelEndpoint resolveDirectly(@NonNull ModelPoolPort pool) {
        List<ModelDescriptor> models = pool.listModels();
        ModelRef defaultRef = pool.globalDefaults().get(ModelCapabilitySlot.DEFAULT_EMBEDDING);
        if (defaultRef != null) {
            for (ModelDescriptor descriptor : models) {
                if (descriptor.ref().equals(defaultRef)
                        && descriptor.configured()
                        && descriptor.supports(ModelCapability.EMBEDDING)) {
                    ResolvedModelEndpoint endpoint = pool.resolveEndpoint(defaultRef);
                    if (endpoint != null) {
                        return endpoint;
                    }
                }
            }
        }
        for (ModelDescriptor descriptor : models) {
            if (descriptor.configured() && descriptor.supports(ModelCapability.EMBEDDING)) {
                ResolvedModelEndpoint endpoint = pool.resolveEndpoint(descriptor.ref());
                if (endpoint != null) {
                    return endpoint;
                }
            }
        }
        return null;
    }
}
