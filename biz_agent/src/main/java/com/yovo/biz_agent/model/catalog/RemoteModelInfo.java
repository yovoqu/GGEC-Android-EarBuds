package com.yovo.biz_agent.model.catalog;

import androidx.annotation.NonNull;

import java.util.Objects;
import java.util.Set;

/** 远端平台返回的模型规格描述（纯 Java 值对象）。 */
public record RemoteModelInfo(
        @NonNull String id,
        @NonNull String displayName,
        int contextWindow,
        int maxOutputTokens,
        @NonNull Set<RemoteModelFeature> features,
        @NonNull RemoteModelCategory category) {

    public RemoteModelInfo {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(displayName, "displayName");
        features = Set.copyOf(Objects.requireNonNull(features, "features"));
        Objects.requireNonNull(category, "category");
    }
}
