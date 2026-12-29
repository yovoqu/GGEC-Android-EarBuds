package com.yovo.biz_agent.internal.kernel.skill;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.agent.Modality;
import com.yovo.biz_agent.model.skill.SkillManifest;

import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;

/**
 * 技能兼容性统一守卫：确保 {@code listAvailableForAgent(...)} 与 {@code activate(...)} 使用完全一致的判定逻辑，
 * 同时强制校验 Agent 可见工具集（{@code requiredTools}）与当前激活模态（{@code allowedModalities}）。
 */
public final class SkillCompatibilityGuard {

    /** 兼容性评估结论。 */
    public record CompatibilityResult(
            boolean compatible,
            @NonNull Set<String> missingTools,
            boolean modalityMismatch,
            @Nullable String reason) {

        public CompatibilityResult {
            missingTools = Set.copyOf(Objects.requireNonNull(missingTools, "missingTools"));
        }

        @NonNull
        public static CompatibilityResult ok() {
            return new CompatibilityResult(true, Set.of(), false, null);
        }

        @NonNull
        public static CompatibilityResult incompatible(
                @NonNull Set<String> missingTools,
                boolean modalityMismatch,
                @NonNull String reason) {
            return new CompatibilityResult(false, missingTools, modalityMismatch, reason);
        }
    }

    private SkillCompatibilityGuard() {
    }

    /**
     * 评估指定技能在给定 Agent 工具集合与活跃模态集合下是否兼容。
     *
     * @param manifest              技能元数据清单
     * @param visibleToolsForAgent  当前 Agent 可见工具名称集合
     * @param activeModalities      当前活跃模态集合；为空集合时表示不做模态过滤
     */
    @NonNull
    public static CompatibilityResult evaluate(
            @NonNull SkillManifest manifest,
            @NonNull Set<String> visibleToolsForAgent,
            @NonNull Set<Modality> activeModalities) {
        Objects.requireNonNull(manifest, "manifest");
        Objects.requireNonNull(visibleToolsForAgent, "visibleToolsForAgent");
        Objects.requireNonNull(activeModalities, "activeModalities");

        Set<String> missingTools = new LinkedHashSet<>();
        for (String requiredTool : manifest.requiredTools()) {
            if (!visibleToolsForAgent.contains(requiredTool)) {
                missingTools.add(requiredTool);
            }
        }

        boolean modalityMismatch = false;
        if (!activeModalities.isEmpty() && !manifest.allowedModalities().isEmpty()) {
            boolean anyOverlap = false;
            for (Modality allowed : manifest.allowedModalities()) {
                if (activeModalities.contains(allowed)) {
                    anyOverlap = true;
                    break;
                }
            }
            modalityMismatch = !anyOverlap;
        }

        if (missingTools.isEmpty() && !modalityMismatch) {
            return CompatibilityResult.ok();
        }

        StringBuilder reason = new StringBuilder();
        if (!missingTools.isEmpty()) {
            reason.append("missing required tools: ").append(missingTools);
        }
        if (modalityMismatch) {
            if (reason.length() > 0) {
                reason.append("; ");
            }
            reason.append("modality mismatch: allowed=")
                    .append(manifest.allowedModalities())
                    .append(", active=")
                    .append(activeModalities);
        }
        return CompatibilityResult.incompatible(missingTools, modalityMismatch, reason.toString());
    }
}
