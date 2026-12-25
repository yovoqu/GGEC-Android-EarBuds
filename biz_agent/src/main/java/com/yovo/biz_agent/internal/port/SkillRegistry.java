package com.yovo.biz_agent.internal.port;

import com.yovo.biz_agent.api.AgentSubscription;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.tool.SkillDescriptor;

import java.util.List;

/** 渐进式披露技能提供者与注册中心。 */
public interface SkillRegistry {

    @NonNull
    AgentSubscription register(@NonNull SkillDescriptor descriptor, @NonNull String fullInstructions);

    @NonNull
    List<SkillDescriptor> listDescriptors();

    @Nullable
    String resolveInstructions(@NonNull String skillId);
}
