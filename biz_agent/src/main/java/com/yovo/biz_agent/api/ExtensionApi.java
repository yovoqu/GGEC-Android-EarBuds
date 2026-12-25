package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.tool.SkillDescriptor;
import com.yovo.biz_agent.spi.Guardrail;
import com.yovo.biz_agent.spi.ResourceProvider;
import com.yovo.biz_agent.spi.ToolExecutor;

/**
 * 宿主运行时动态扩展面（工具、只读资源、渐进技能与护栏均返回可取消订阅句柄）。
 */
public interface ExtensionApi {

    @NonNull
    AgentSubscription registerTool(@NonNull ToolExecutor tool);

    @NonNull
    AgentSubscription registerResource(@NonNull ResourceProvider resource);

    @NonNull
    AgentSubscription registerSkill(@NonNull SkillDescriptor skill, @NonNull String bodyMarkdown);

    @NonNull
    AgentSubscription registerGuardrail(@NonNull Guardrail guardrail);
}
