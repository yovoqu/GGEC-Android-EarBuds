package com.yovo.biz_agent.internal.kernel.mcp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.model.mcp.McpPromptDefinition;
import com.yovo.biz_agent.model.mcp.McpPromptMessage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.skill.SkillSourcePriority;
import com.yovo.biz_agent.model.tool.SkillDescriptor;
import com.yovo.biz_agent.spi.SkillSource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;

/**
 * MCP Prompts 结构化提示词桥接器（暴露 {@code prompts/list} 与 {@code prompts/get}，
 * 同时实现 {@link SkillSource}（优先级 {@link SkillSourcePriority#MCP_PROMPT_BRIDGE}）直接接入 {@code SkillEngineImpl}）。
 */
public final class McpPromptBridge implements SkillSource {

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
    private final Map<String, String> normalizedToRawName = new LinkedHashMap<>();
    private final Map<String, String> rawToNormalizedName = new LinkedHashMap<>();
    private final CopyOnWriteArrayList<Runnable> changeListeners = new CopyOnWriteArrayList<>();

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
            normalizedToRawName.clear();
            rawToNormalizedName.clear();
            for (McpPromptDefinition def : definitions) {
                String rawName = def.name();
                prompts.put(rawName, def);
                String skillName = allocateUniqueSkillNameLocked(rawName);
                normalizedToRawName.put(skillName, rawName);
                rawToNormalizedName.put(rawName, skillName);
            }
        }
        this.remoteClient = client;
        notifyChangeListeners();
    }

    public void clear() {
        boolean hadPrompts;
        synchronized (lock) {
            hadPrompts = !prompts.isEmpty();
            prompts.clear();
            normalizedToRawName.clear();
            rawToNormalizedName.clear();
        }
        this.remoteClient = null;
        if (hadPrompts) {
            notifyChangeListeners();
        }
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
            McpPromptDefinition exact = prompts.get(name);
            if (exact != null) {
                return exact;
            }
            String raw = normalizedToRawName.get(name);
            return raw != null ? prompts.get(raw) : null;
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
        String rawPromptName = definition != null ? definition.name() : promptName;
        if (definition != null) {
            for (McpPromptDefinition.PromptArgument arg : definition.arguments()) {
                if (arg.required() && !arguments.containsKey(arg.name())) {
                    return McpFutures.failed(
                            new IllegalArgumentException("Missing required prompt argument: " + arg.name()));
                }
            }
        }
        return client.getPrompt(rawPromptName, Map.copyOf(arguments));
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

    // -----------------------------------------------------------------------
    // SkillSource SPI implementation (plugs directly into SkillEngineImpl)
    // -----------------------------------------------------------------------

    @NonNull
    @Override
    public String sourceId() {
        return "mcp-prompt:" + serverId;
    }

    @NonNull
    @Override
    public SkillSourcePriority priority() {
        return SkillSourcePriority.MCP_PROMPT_BRIDGE;
    }

    @NonNull
    @Override
    public AgentSubscription onChanged(@NonNull Runnable listener) {
        Objects.requireNonNull(listener, "listener");
        changeListeners.addIfAbsent(listener);
        return () -> changeListeners.remove(listener);
    }

    @NonNull
    @Override
    public List<SkillEntryHandle> scan() {
        List<Map.Entry<String, McpPromptDefinition>> entries;
        synchronized (lock) {
            entries = new ArrayList<>(normalizedToRawName.size());
            for (Map.Entry<String, String> pair : normalizedToRawName.entrySet()) {
                McpPromptDefinition def = prompts.get(pair.getValue());
                if (def != null) {
                    entries.add(Map.entry(pair.getKey(), def));
                }
            }
        }
        List<SkillEntryHandle> handles = new ArrayList<>(entries.size());
        for (Map.Entry<String, McpPromptDefinition> entry : entries) {
            String normalizedSkillName = entry.getKey();
            McpPromptDefinition def = entry.getValue();
            String description = def.description().isBlank()
                    ? "MCP prompt '" + def.name() + "' from server '" + serverId + "'"
                    : def.description();
            StringBuilder md = new StringBuilder();
            md.append("---\n");
            md.append("name: ").append(normalizedSkillName).append('\n');
            md.append("description: ").append(escapeYamlSingleLine(description)).append('\n');
            md.append("tags: [mcp, ").append(escapeYamlSingleLine(serverId)).append("]\n");
            md.append("---\n\n");
            md.append(buildPromptBody(def, null));
            handles.add(new SkillEntryHandle(
                    normalizedSkillName,
                    md.toString(),
                    List.of()));
        }
        return List.copyOf(handles);
    }

    @Nullable
    @Override
    public String loadBody(@NonNull String skillName) {
        Objects.requireNonNull(skillName, "skillName");
        McpPromptDefinition def;
        synchronized (lock) {
            String rawName = normalizedToRawName.get(skillName);
            if (rawName != null) {
                def = prompts.get(rawName);
            } else {
                def = prompts.get(skillName);
            }
        }
        if (def == null) {
            return null;
        }
        boolean hasRequiredArgs = false;
        for (McpPromptDefinition.PromptArgument arg : def.arguments()) {
            if (arg.required()) {
                hasRequiredArgs = true;
                break;
            }
        }
        List<McpPromptMessage> fetched = null;
        if (!hasRequiredArgs && remoteClient != null) {
            try {
                fetched = getPrompt(def.name(), Map.of()).get(3, TimeUnit.SECONDS);
            } catch (Exception ignored) {
                fetched = null;
            }
        }
        return buildPromptBody(def, fetched);
    }

    /** 将任意 MCP 远端 Prompt 名称规范化为合法 kebab-case Skill 名称（长度 <= 64）。 */
    @NonNull
    public static String normalizePromptSkillName(@NonNull String rawPromptName) {
        Objects.requireNonNull(rawPromptName, "rawPromptName");
        String lower = rawPromptName.trim().toLowerCase(Locale.ROOT);
        StringBuilder sb = new StringBuilder(lower.length());
        boolean prevDash = true;
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            boolean alnum = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9');
            if (alnum) {
                sb.append(c);
                prevDash = false;
            } else if (!prevDash) {
                sb.append('-');
                prevDash = true;
            }
        }
        int len = sb.length();
        while (len > 0 && sb.charAt(len - 1) == '-') {
            len--;
        }
        String normalized = len == 0 ? "mcp-prompt" : sb.substring(0, len);
        if (normalized.length() > 64) {
            normalized = normalized.substring(0, 64);
            while (normalized.endsWith("-")) {
                normalized = normalized.substring(0, normalized.length() - 1);
            }
            if (normalized.isEmpty()) {
                normalized = "mcp-prompt";
            }
        }
        return normalized;
    }

    @NonNull
    private String allocateUniqueSkillNameLocked(@NonNull String rawPromptName) {
        String base = normalizePromptSkillName(rawPromptName);
        if (!normalizedToRawName.containsKey(base)) {
            return base;
        }
        for (int suffix = 2; suffix < 1000; suffix++) {
            String suffixStr = "-" + suffix;
            int maxBaseLen = Math.max(1, 64 - suffixStr.length());
            String truncated = base.length() > maxBaseLen ? base.substring(0, maxBaseLen) : base;
            while (truncated.endsWith("-")) {
                truncated = truncated.substring(0, truncated.length() - 1);
            }
            if (truncated.isEmpty()) {
                truncated = "mcp-prompt";
            }
            String candidate = truncated + suffixStr;
            if (!normalizedToRawName.containsKey(candidate)) {
                return candidate;
            }
        }
        return base;
    }

    private void notifyChangeListeners() {
        for (Runnable listener : changeListeners) {
            try {
                listener.run();
            } catch (RuntimeException ignored) {
            }
        }
    }

    @Nullable
    @Override
    public byte[] loadResource(@NonNull String skillName, @NonNull String relativePath) {
        return null;
    }

    @NonNull
    private String buildPromptBody(
            @NonNull McpPromptDefinition def,
            @Nullable List<McpPromptMessage> fetchedMessages) {
        StringBuilder sb = new StringBuilder();
        sb.append("# ").append(def.name()).append('\n');
        if (!def.description().isBlank()) {
            sb.append(def.description()).append('\n');
        }
        if (!def.arguments().isEmpty()) {
            sb.append("\n## Arguments\n");
            for (McpPromptDefinition.PromptArgument arg : def.arguments()) {
                sb.append("- `").append(arg.name()).append('`');
                if (arg.required()) {
                    sb.append(" (required)");
                }
                if (!arg.description().isBlank()) {
                    sb.append(": ").append(arg.description());
                }
                sb.append('\n');
            }
        }
        if (fetchedMessages != null && !fetchedMessages.isEmpty()) {
            sb.append("\n## Prompt Content\n");
            for (McpPromptMessage msg : fetchedMessages) {
                sb.append("### ").append(msg.role()).append('\n');
                for (ContentPart part : msg.content()) {
                    if (part instanceof ContentPart.Text t) {
                        sb.append(t.text()).append('\n');
                    }
                }
            }
        }
        return sb.toString().trim();
    }

    @NonNull
    private static String escapeYamlSingleLine(@NonNull String text) {
        String singleLine = text.replace('\r', ' ').replace('\n', ' ').trim();
        if (singleLine.contains(":") || singleLine.contains("#")
                || singleLine.startsWith("[") || singleLine.startsWith("{")) {
            return "\"" + singleLine.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
        }
        return singleLine;
    }
}
