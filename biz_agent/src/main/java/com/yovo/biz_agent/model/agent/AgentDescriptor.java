package com.yovo.biz_agent.model.agent;

import com.yovo.biz_agent.model.session.ExecutionChannel;

import androidx.annotation.NonNull;

import java.util.Objects;
import java.util.Set;

/** Agent 静态身份描述（目录发现、仲裁优先级与模态声明）。 */
public record AgentDescriptor(
        @NonNull String id,
        @NonNull String displayName,
        @NonNull String description,
        @NonNull AgentArchetype archetype,
        @NonNull ExecutionChannel channel,
        int priority,
        @NonNull Set<Modality> inputModalities,
        @NonNull Set<Modality> outputModalities,
        @NonNull Set<String> capabilityTags) {

    public AgentDescriptor {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(displayName, "displayName");
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(archetype, "archetype");
        Objects.requireNonNull(channel, "channel");
        inputModalities = Set.copyOf(Objects.requireNonNull(inputModalities, "inputModalities"));
        outputModalities = Set.copyOf(Objects.requireNonNull(outputModalities, "outputModalities"));
        capabilityTags = Set.copyOf(Objects.requireNonNull(capabilityTags, "capabilityTags"));
    }
}
