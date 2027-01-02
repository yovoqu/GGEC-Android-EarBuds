package com.yovo.biz_agent.api;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.agent.AgentDescriptor;

import java.util.List;

/**
 * Registered agent discovery and capability-based resolution API.
 * <p>Allows host adapters to resolve agents purely by {@link com.yovo.biz_agent.spi.AgentCapabilities}
 * without importing concrete built-in plugin classes.</p>
 */
public interface AgentCatalogApi {

    @NonNull
    List<AgentDescriptor> listAgents();

    @Nullable
    AgentDescriptor findAgent(@NonNull String agentId);

    @Nullable
    String findAgentIdByCapability(@NonNull String capability);

    @Nullable
    String resolveDefaultPersonalAgentId();
}
