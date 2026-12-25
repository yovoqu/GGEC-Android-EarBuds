package com.yovo.biz_agent.model.model;


import androidx.annotation.NonNull;

import java.util.Objects;
import java.util.Set;

/** Agent 声明的能力需求（ModelRouter 据此自动匹配、评分与降级）。 */
public record ModelRequirement(
        @NonNull ModelCapabilitySlot defaultSlot,
        @NonNull Set<ModelCapability> requiredCapabilities,
        @NonNull Set<ModelCapability> preferredCapabilities,
        @NonNull ModelTier preferredTier,
        int minContextWindow) {

    public ModelRequirement {
        Objects.requireNonNull(defaultSlot, "defaultSlot");
        requiredCapabilities = Set.copyOf(Objects.requireNonNull(requiredCapabilities, "requiredCapabilities"));
        preferredCapabilities = Set.copyOf(Objects.requireNonNull(preferredCapabilities, "preferredCapabilities"));
        Objects.requireNonNull(preferredTier, "preferredTier");
        minContextWindow = Math.max(0, minContextWindow);
    }
}
