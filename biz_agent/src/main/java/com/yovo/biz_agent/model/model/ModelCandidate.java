package com.yovo.biz_agent.model.model;

import androidx.annotation.NonNull;

import java.util.Objects;

/** 供 UI 展示的某 Agent 兼容模型候选项。 */
public record ModelCandidate(
        @NonNull ModelDescriptor descriptor,
        boolean activeForAgent,
        boolean circuitOpen,
        int compatibilityScore) {

    public ModelCandidate {
        Objects.requireNonNull(descriptor, "descriptor");
    }
}
