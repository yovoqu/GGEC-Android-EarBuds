package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.tool.SkillDescriptor;
import com.yovo.biz_agent.spi.Guardrail;
import com.yovo.biz_agent.spi.ResourceProvider;
import com.yovo.biz_agent.spi.ToolExecutor;

import java.util.List;

/**
 * 宿主运行时动态扩展面（工具、只读资源、渐进技能与护栏均返回可取消订阅句柄）。
 * <p>工具注册支持按 {@code ownerId} 命名空间隔离（例如不同外设终端或插件各自独占命名空间），
 * 任一命名空间的工具上下线均会自动通知活跃实时会话同步远端工具清单。</p>
 */
public interface ExtensionApi {

    @NonNull
    AgentSubscription registerTool(@NonNull ToolExecutor tool);

    /** 在指定命名空间（如某终端 ID 或模块 ID）下注册单个工具，与其他命名空间严格隔离。 */
    @NonNull
    default AgentSubscription registerTool(@NonNull String ownerId, @NonNull ToolExecutor tool) {
        return registerTool(tool);
    }

    /** 原子替换指定命名空间的全部工具集，返回一键注销该命名空间的订阅句柄。 */
    @NonNull
    default AgentSubscription registerTools(@NonNull String ownerId, @NonNull List<ToolExecutor> tools) {
        List<AgentSubscription> subs = new java.util.ArrayList<>(tools.size());
        for (ToolExecutor tool : tools) {
            subs.add(registerTool(ownerId, tool));
        }
        return () -> {
            for (AgentSubscription sub : subs) {
                sub.cancel();
            }
        };
    }

    /** 注销指定命名空间下的全部工具。 */
    default void unregisterToolsByOwner(@NonNull String ownerId) {
    }

    /**
     * 查询宿主扩展工具在运行时对外暴露的规范化名称（含命名空间前缀），
     * 便于技能说明与资源上下文中的工具名与模型实际可调用工具表保持 100% 一致。
     */
    @NonNull
    default String canonicalToolName(@NonNull String ownerId, @NonNull String originalToolName) {
        return originalToolName;
    }

    @NonNull
    AgentSubscription registerResource(@NonNull ResourceProvider resource);

    @NonNull
    AgentSubscription registerSkill(@NonNull SkillDescriptor skill, @NonNull String bodyMarkdown);

    /** 在指定命名空间下注册动态技能（用于宿主设备节点零抖动增量同步）。 */
    @NonNull
    default AgentSubscription registerSkill(
            @NonNull String ownerId,
            @NonNull SkillDescriptor skill,
            @NonNull String bodyMarkdown) {
        return registerSkill(skill, bodyMarkdown);
    }

    /** 注销指定命名空间下的全部动态技能。 */
    default void unregisterSkillsByOwner(@NonNull String ownerId) {
    }

    @NonNull
    AgentSubscription registerGuardrail(@NonNull Guardrail guardrail);
}
