package com.yovo.biz_agent.internal.port;

import com.yovo.biz_agent.spi.AgentPlugin;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.agent.AgentDescriptor;

import java.util.List;

/** 多 Agent 插件注册表。 */
public interface AgentRegistry {

    void register(@NonNull AgentPlugin plugin);

    void unregister(@NonNull String agentId);

    @Nullable
    AgentPlugin find(@NonNull String agentId);

    @Nullable
    AgentPlugin findByCapability(@NonNull String capabilityTag);

    @NonNull
    List<AgentDescriptor> listAll();
}
