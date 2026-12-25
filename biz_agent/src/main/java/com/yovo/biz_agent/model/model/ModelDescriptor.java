package com.yovo.biz_agent.model.model;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.Objects;
import java.util.Set;

/** 统一模型目录项（文本平台模型与实时语音模型统一抽象，零凭据外泄）。 */
public record ModelDescriptor(
        @NonNull ModelRef ref,
        @NonNull String displayName,
        @Nullable String subtitle,
        @NonNull ModelTransportKind transportKind,
        @NonNull ModelTier tier,
        @NonNull Set<ModelCapability> capabilities,
        @Nullable Integer contextWindow,
        @Nullable Integer maxOutputTokens,
        boolean configured) {

    public ModelDescriptor {
        Objects.requireNonNull(ref, "ref");
        Objects.requireNonNull(displayName, "displayName");
        Objects.requireNonNull(transportKind, "transportKind");
        Objects.requireNonNull(tier, "tier");
        capabilities = Set.copyOf(Objects.requireNonNull(capabilities, "capabilities"));
    }

    public boolean supportsAll(@NonNull Set<ModelCapability> required) {
        return capabilities.containsAll(required);
    }

    public boolean supports(@NonNull ModelCapability capability) {
        return capabilities.contains(capability);
    }
}
