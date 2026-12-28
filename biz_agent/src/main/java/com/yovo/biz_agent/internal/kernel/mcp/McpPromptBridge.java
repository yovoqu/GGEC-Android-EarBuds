package com.yovo.biz_agent.internal.kernel.mcp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.mcp.McpPromptDefinition;
import com.yovo.biz_agent.model.mcp.McpPromptMessage;
import com.yovo.biz_agent.model.tool.SkillDescriptor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * MCP Prompts 结构化提示词桥接器（暴露 {@code prompts/list} 与 {@code prompts/get}，并提供只读 {@link SkillDescriptor} 映射以便无缝桥接 Skill Engine）。
 */
public final class McpPromptBridge {

    @FunctionalInterface
    public interface RemotePromptClient {
        @NonNull
        CompletableFuture<List<McpPromptMessage>> getPrompt(
                @NonNull String promptName,
                @NonNull Map<String, String> arguments);
    }

    private final String serverId;
    private final Object lock = new Object();
    private final Map<String, McpPromptDefinition> prompts = new LinkedHashMap<>();

    @Nullable
    private volatile RemotePromptClient remoteClient;

    public McpPromptBridge(@NonNull String serverId) {
        this.serverId = Objects.requireNonNull(serverId, "serverId");
    }

    public void syncPrompts(
            @NonNull List<McpPromptDefinition> definitions,
            @NonNull RemotePromptClient client) {
        Objects.requireNonNull(definitions, "definitions");
        Objects.requireNonNull(client, "client");
        synchronized (lock) {
            prompts.clear();
            for (McpPromptDefinition def : definitions) {
                prompts.put(def.name(), def);
            }
        }
        this.remoteClient = client;
    }

    public void clear() {
        synchronized (lock) {
            prompts.clear();
        }
        this.remoteClient = null;
    }

    @NonNull
    public List<McpPromptDefinition> listPrompts() {
        synchronized (lock) {
            return List.copyOf(new ArrayList<>(prompts.values()));
        }
    }

    @Nullable
    public McpPromptDefinition findPrompt(@NonNull String name) {
        Objects.requireNonNull(name, "name");
        synchronized (lock) {
            return prompts.get(name);
        }
    }

    @NonNull
    public CompletableFuture<List<McpPromptMessage>> getPrompt(
            @NonNull String promptName,
            @NonNull Map<String, String> arguments) {
        Objects.requireNonNull(promptName, "promptName");
        Objects.requireNonNull(arguments, "arguments");
        RemotePromptClient client = remoteClient;
        if (client == null) {
            return McpFutures.failed(
                    new IllegalStateException("MCP server '" + serverId + "' is not connected"));
        }
        McpPromptDefinition definition = findPrompt(promptName);
        if (definition != null) {
            for (McpPromptDefinition.PromptArgument arg : definition.arguments()) {
                if (arg.required() && !arguments.containsKey(arg.name())) {
                    return McpFutures.failed(
                            new IllegalArgumentException("Missing required prompt argument: " + arg.name()));
                }
            }
        }
        return client.getPrompt(promptName, Map.copyOf(arguments));
    }

    /** 将已发现的 MCP Prompts 映射为只读 {@link SkillDescriptor}，供 Skill Engine 按需激活。 */
    @NonNull
    public List<SkillDescriptor> toSkillDescriptors() {
        List<McpPromptDefinition> defs = listPrompts();
        List<SkillDescriptor> out = new ArrayList<>(defs.size());
        for (McpPromptDefinition def : defs) {
            String skillId = "mcp_prompt__" + serverId + "__" + def.name();
            String trigger = def.description().isBlank()
                    ? "MCP prompt '" + def.name() + "' from server '" + serverId + "'"
                    : def.description();
            out.add(new SkillDescriptor(
                    skillId,
                    def.name(),
                    trigger,
                    Set.of("mcp:" + serverId),
                    List.of("mcp-prompt://" + serverId + "/" + def.name())));
        }
        return List.copyOf(out);
    }
}
