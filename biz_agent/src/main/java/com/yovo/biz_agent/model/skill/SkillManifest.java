package com.yovo.biz_agent.model.skill;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.agent.Modality;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 技能 Level 1 不可变元数据清单（常驻内存索引，不含大体积 Level 2 正文）。
 */
public record SkillManifest(
        @NonNull String name,
        @NonNull String description,
        @NonNull String version,
        @Nullable String license,
        @NonNull String sourceId,
        @NonNull SkillSourcePriority sourcePriority,
        @NonNull Set<String> requiredTools,
        @NonNull Set<Modality> allowedModalities,
        @NonNull Set<String> tags,
        @NonNull List<String> resourcePaths,
        @NonNull String contentHash) {

    public SkillManifest {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(sourceId, "sourceId");
        Objects.requireNonNull(sourcePriority, "sourcePriority");
        Objects.requireNonNull(requiredTools, "requiredTools");
        Objects.requireNonNull(allowedModalities, "allowedModalities");
        Objects.requireNonNull(tags, "tags");
        Objects.requireNonNull(resourcePaths, "resourcePaths");
        Objects.requireNonNull(contentHash, "contentHash");
        if (name.isBlank()) {
            throw new IllegalArgumentException("Skill name must not be blank");
        }
        if (description.isBlank()) {
            throw new IllegalArgumentException("Skill description must not be blank");
        }
        version = version.isBlank() ? "1.0.0" : version.trim();
        requiredTools = Set.copyOf(requiredTools);
        allowedModalities = Set.copyOf(allowedModalities);
        tags = Set.copyOf(tags);
        resourcePaths = List.copyOf(resourcePaths);
    }
}
