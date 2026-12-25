package com.yovo.biz_agent.model.catalog;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * 平台服务商模板元信息（纯 Java 值对象，与底层协议 SDK 解耦）。
 */
public record ProviderTemplate(
        @NonNull String templateId,
        @NonNull String displayName,
        @NonNull String defaultBaseUrl,
        @NonNull List<String> protocolIds,
        boolean custom,
        @NonNull String apiKeyHint,
        @Nullable String consoleUrl) {

    public ProviderTemplate {
        Objects.requireNonNull(templateId, "templateId");
        Objects.requireNonNull(displayName, "displayName");
        Objects.requireNonNull(defaultBaseUrl, "defaultBaseUrl");
        protocolIds = List.copyOf(Objects.requireNonNull(protocolIds, "protocolIds"));
        Objects.requireNonNull(apiKeyHint, "apiKeyHint");
    }
}
