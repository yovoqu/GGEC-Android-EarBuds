package com.yovo.biz_agent.internal.port;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;
import java.util.concurrent.CompletableFuture;

/** 纯 Java 向量嵌入抽象端口（隔离底层 ModelGatewayPort 与具体模型厂商，服务 Memory Engine 异步向量化与混合检索）。 */
public interface EmbeddingPort {

    boolean isAvailable();

    @Nullable
    String activeModelId();

    int dimensions();

    @NonNull
    CompletableFuture<List<float[]>> embedBatch(@NonNull List<String> texts);
}
