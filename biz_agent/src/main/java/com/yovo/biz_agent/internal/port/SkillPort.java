package com.yovo.biz_agent.internal.port;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.agent.Modality;
import com.yovo.biz_agent.model.skill.ActivatedSkillPayload;
import com.yovo.biz_agent.model.skill.SkillManifest;
import com.yovo.biz_agent.model.skill.SkillResourcePayload;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * 平台内部核心端口：面向 Context Engine、ReasoningLoop 与内置激活工具的技能渐进式披露契约。
 */
public interface SkillPort {

    /** 解析指定 Agent 在给定可用工具集合下可发现的 Level 1 技能清单（确定性按名称排序）。 */
    @NonNull
    List<SkillManifest> listAvailableForAgent(
            @NonNull String agentId,
            @NonNull Set<String> availableTools);

    /** 结合模态约束解析可用技能清单（空 {@code supportedModalities} 表示不做模态过滤）。 */
    @NonNull
    default List<SkillManifest> listAvailableForAgent(
            @NonNull String agentId,
            @NonNull Set<String> availableTools,
            @NonNull Set<Modality> supportedModalities) {
        List<SkillManifest> candidates = listAvailableForAgent(agentId, availableTools);
        if (supportedModalities.isEmpty()) {
            return candidates;
        }
        List<SkillManifest> filtered = new ArrayList<>(candidates.size());
        for (SkillManifest manifest : candidates) {
            if (manifest.allowedModalities().isEmpty()) {
                filtered.add(manifest);
                continue;
            }
            for (Modality modality : manifest.allowedModalities()) {
                if (supportedModalities.contains(modality)) {
                    filtered.add(manifest);
                    break;
                }
            }
        }
        return List.copyOf(filtered);
    }

    /** 渲染紧凑、确定性排序的 Zone A Level 1 技能目录提示词片段；无可用技能时返回空串。 */
    @NonNull
    String renderLevel1CatalogPrompt(@NonNull List<SkillManifest> availableSkills);

    /**
     * Level 2 激活：在指定会话中按激活时间有序追加技能正文；重复激活保持幂等且绝不重排既有顺序。
     */
    @NonNull
    ActivatedSkillPayload activate(@NonNull String sessionId, @NonNull String skillName);

    /**
     * Level 2 激活（带 Agent 工具与模态兼容性守卫）：统一经过 {@code SkillCompatibilityGuard} 校验。
     */
    @NonNull
    default ActivatedSkillPayload activate(
            @NonNull String sessionId,
            @NonNull String skillName,
            @NonNull Set<String> availableTools,
            @NonNull Set<Modality> activeModalities) {
        return activate(sessionId, skillName);
    }

    /**
     * Level 2 激活（带 Agent 维度允许/禁用策略过滤）。
     */
    @NonNull
    default ActivatedSkillPayload activateForAgent(
            @NonNull String sessionId,
            @NonNull String agentId,
            @NonNull String skillName) {
        return activate(sessionId, skillName);
    }

    /**
     * Level 2 激活（同时应用 Agent 策略过滤、工具依赖与模态兼容性守卫）。
     */
    @NonNull
    default ActivatedSkillPayload activate(
            @NonNull String sessionId,
            @NonNull String agentId,
            @NonNull String skillName,
            @NonNull Set<String> availableTools,
            @NonNull Set<Modality> activeModalities) {
        return activate(sessionId, skillName, availableTools, activeModalities);
    }

    /** 显式从指定会话卸载已激活技能，返回是否实际发生卸载。 */
    boolean deactivate(@NonNull String sessionId, @NonNull String skillName);

    /**
     * Level 3 附属资源懒加载：严格经过路径沙箱校验，仅允许读取已激活技能的 {@code references/} 或 {@code assets/} 文件。
     */
    @NonNull
    SkillResourcePayload readResource(
            @NonNull String sessionId,
            @NonNull String skillName,
            @NonNull String relativePath);

    /** 按激活时间先后顺序返回指定会话当前全部已激活技能载荷（保障 Zone B Prompt Cache 顺序稳定）。 */
    @NonNull
    List<ActivatedSkillPayload> listActivatedInSession(@NonNull String sessionId);

    /** 查询指定技能是否已在给定会话中处于激活态。 */
    default boolean isActivatedInSession(@NonNull String sessionId, @NonNull String skillName) {
        for (ActivatedSkillPayload payload : listActivatedInSession(sessionId)) {
            if (payload.skillName().equals(skillName)) {
                return true;
            }
        }
        return false;
    }

    /** 会话结束时清空该会话的全部已激活技能状态。 */
    void clearSession(@NonNull String sessionId);

    /** 当动态工具集合变更（如外部能力/MCP 工具上下线）时，实时翻转受影响技能的 UNAVAILABLE <-> AVAILABLE 状态。 */
    void onAvailableToolsChanged(@NonNull Set<String> availableToolNames);
}
