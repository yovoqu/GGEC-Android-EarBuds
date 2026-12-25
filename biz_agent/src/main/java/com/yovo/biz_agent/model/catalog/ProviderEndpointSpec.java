package com.yovo.biz_agent.model.catalog;

import androidx.annotation.NonNull;

import java.util.Objects;

/** 平台端点连接凭据与协议描述（供模型拉取与延迟测速使用）。 */
public record ProviderEndpointSpec(
        @NonNull String instanceId,
        @NonNull String templateId,
        @NonNull String baseUrl,
        @NonNull String protocolId,
        @NonNull String apiKey) {

    public ProviderEndpointSpec {
        Objects.requireNonNull(instanceId, "instanceId");
        Objects.requireNonNull(templateId, "templateId");
        Objects.requireNonNull(baseUrl, "baseUrl");
        Objects.requireNonNull(protocolId, "protocolId");
        Objects.requireNonNull(apiKey, "apiKey");
    }
}
