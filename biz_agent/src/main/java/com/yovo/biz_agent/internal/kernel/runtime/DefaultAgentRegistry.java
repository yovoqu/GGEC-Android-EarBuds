package com.yovo.biz_agent.internal.kernel.runtime;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.internal.port.AgentRegistry;
import com.yovo.biz_agent.model.agent.AgentDescriptor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** 多 Agent 插件注册表实现。 */
public final class DefaultAgentRegistry implements AgentRegistry {

    private final Map<String, AgentPlugin> plugins = new LinkedHashMap<>();

    @Override
    public synchronized void register(@NonNull AgentPlugin plugin) {
        Objects.requireNonNull(plugin, "plugin");
        plugins.put(plugin.spec().descriptor().id(), plugin);
    }

    @Override
    public synchronized void unregister(@NonNull String agentId) {
        plugins.remove(Objects.requireNonNull(agentId, "agentId"));
    }

    @Nullable
    @Override
    public synchronized AgentPlugin find(@NonNull String agentId) {
        return plugins.get(agentId);
    }

    @Nullable
    @Override
    public synchronized AgentPlugin findByCapability(@NonNull String capabilityTag) {
        for (AgentPlugin plugin : plugins.values()) {
            if (plugin.spec().descriptor().capabilityTags().contains(capabilityTag)) {
                return plugin;
            }
        }
        return null;
    }

    @NonNull
    @Override
    public synchronized List<AgentDescriptor> listAll() {
        List<AgentDescriptor> list = new ArrayList<>(plugins.size());
        for (AgentPlugin plugin : plugins.values()) {
            list.add(plugin.spec().descriptor());
        }
        return List.copyOf(list);
    }
}
