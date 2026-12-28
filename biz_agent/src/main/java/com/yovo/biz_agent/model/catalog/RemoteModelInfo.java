package com.yovo.biz_agent.model.catalog;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;
import java.util.Set;

/** 远端平台返回的模型规格描述（纯 Java 值对象；平台未上报限额时对应字段为 {@code null}）。 */
public record RemoteModelInfo(
        @NonNull String id,
        @NonNull String displayName,
        @Nullable Integer contextWindow,
        @Nullable Integer maxOutputTokens,
        @NonNull Set<RemoteModelFeature> features,
        @NonNull RemoteModelCategory category) {

    public RemoteModelInfo {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(displayName, "displayName");
        features = Set.copyOf(Objects.requireNonNull(features, "features"));
        Objects.requireNonNull(category, "category");
    }
}
