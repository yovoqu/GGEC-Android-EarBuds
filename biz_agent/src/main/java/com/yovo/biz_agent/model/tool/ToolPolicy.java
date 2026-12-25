package com.yovo.biz_agent.model.tool;

import androidx.annotation.NonNull;

import java.util.Objects;
import java.util.Set;

/** Agent 工具可见性过滤策略（只认公共/外部工具标签，绝不写死其他 Agent）。 */
public record ToolPolicy(
        @NonNull Set<String> allowedTags,
        @NonNull Set<String> deniedToolNames,
        int maxToolRoundsPerTurn) {

    public static final ToolPolicy ALLOW_ALL_STANDARD =
            new ToolPolicy(Set.of("memory", "vision", "resource", "skill", "external"), Set.of(), 8);

    public static final ToolPolicy NONE =
            new ToolPolicy(Set.of(), Set.of(), 0);

    public ToolPolicy {
        allowedTags = Set.copyOf(Objects.requireNonNull(allowedTags, "allowedTags"));
        deniedToolNames = Set.copyOf(Objects.requireNonNull(deniedToolNames, "deniedToolNames"));
        maxToolRoundsPerTurn = Math.max(0, maxToolRoundsPerTurn);
    }

    public boolean allows(@NonNull ToolSpec spec) {
        if (deniedToolNames.contains(spec.name())) {
            return false;
        }
        if (allowedTags.isEmpty()) {
            return false;
        }
        for (String tag : spec.tags()) {
            if (allowedTags.contains(tag)) {
                return true;
            }
        }
        return false;
    }
}
