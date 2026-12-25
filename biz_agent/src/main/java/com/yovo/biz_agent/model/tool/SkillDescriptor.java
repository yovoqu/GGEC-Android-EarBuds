package com.yovo.biz_agent.model.tool;

import androidx.annotation.NonNull;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/** 渐进式披露技能描述（Stage 1 仅注入轻量元数据，按需激活完整正文与工具）。 */
public record SkillDescriptor(
        @NonNull String id,
        @NonNull String name,
        @NonNull String triggerDescription,
        @NonNull Set<String> toolTags,
        @NonNull List<String> referenceUris) {

    public SkillDescriptor {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(triggerDescription, "triggerDescription");
        toolTags = Set.copyOf(Objects.requireNonNull(toolTags, "toolTags"));
        referenceUris = List.copyOf(Objects.requireNonNull(referenceUris, "referenceUris"));
    }
}
