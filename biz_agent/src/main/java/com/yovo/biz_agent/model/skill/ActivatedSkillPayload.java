package com.yovo.biz_agent.model.skill;

import androidx.annotation.NonNull;

import java.util.List;
import java.util.Objects;

/**
 * Level 2 激活载荷：会话中按激活时间有序追加至 Zone B 的技能正文与附属资源索引。
 */
public record ActivatedSkillPayload(
        @NonNull String skillName,
        @NonNull String version,
        @NonNull String bodyMarkdown,
        @NonNull List<String> resourcePaths,
        long activatedAtMs) {

    public ActivatedSkillPayload {
        Objects.requireNonNull(skillName, "skillName");
        Objects.requireNonNull(version, "version");
        Objects.requireNonNull(bodyMarkdown, "bodyMarkdown");
        resourcePaths = List.copyOf(Objects.requireNonNull(resourcePaths, "resourcePaths"));
    }
}
