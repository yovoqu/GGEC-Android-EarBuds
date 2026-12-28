package com.yovo.biz_agent.model.skill;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * 技能运行期诊断与审计记录（用于调试面板、冲突排查与依赖缺失定位）。
 */
public record SkillInspectionRecord(
        @NonNull String skillName,
        @NonNull String sourceId,
        @NonNull SkillSourcePriority sourcePriority,
        @Nullable SkillManifest manifest,
        @NonNull SkillLifecycleState state,
        @Nullable String diagnosticMessage,
        @Nullable String shadowedBySourceId,
        @NonNull Set<String> missingTools,
        @NonNull List<String> warnings) {

    public SkillInspectionRecord {
        Objects.requireNonNull(skillName, "skillName");
        Objects.requireNonNull(sourceId, "sourceId");
        Objects.requireNonNull(sourcePriority, "sourcePriority");
        Objects.requireNonNull(state, "state");
        missingTools = Set.copyOf(Objects.requireNonNull(missingTools, "missingTools"));
        warnings = List.copyOf(Objects.requireNonNull(warnings, "warnings"));
    }
}
