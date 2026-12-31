package com.yovo.biz_agent.internal.kernel.tool;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.ToolPort;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.ToolExecutor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * 多源工具命名空间解析器与反查映射表：
 * <ul>
 *   <li>来自 {@link ToolOrigin#EXTERNAL_MCP} 的工具统一施加 {@code mcp__<server>__<tool>} 前缀；</li>
 *   <li>来自 {@link ToolOrigin#HOST_ENDPOINT} 的工具统一施加 {@code ep__<endpoint>__<tool>} 前缀；</li>
 *   <li>来自 {@link ToolOrigin#BUILTIN_CORE} / {@link ToolOrigin#AGENT_PRIVATE} 的工具默认保留原始名称，仅在跨源冲突时自动施加确定性后缀隔离；</li>
 *   <li>包装后的 {@link ToolExecutor} 强制绑定来源 {@link ToolOrigin} 与对外规范化名称，杜绝外部源伪造内置身份，并提供 O(1) 反查映射。</li>
 * </ul>
 */
public final class ToolNamespaceResolver {

    /** 解析后的规范化注册条目。 */
    public record ResolvedEntry(
            @NonNull String exposedName,
            @NonNull String sourceOwnerId,
            @NonNull ToolOrigin origin,
            @NonNull String originalToolName,
            @NonNull ToolExecutor wrappedExecutor,
            @NonNull ToolExecutor originalExecutor) {

        @NonNull
        public ToolPort.ToolSourceMapping toSourceMapping() {
            return new ToolPort.ToolSourceMapping(exposedName, sourceOwnerId, origin, originalToolName);
        }
    }

    private record SourceKey(@NonNull String sourceOwnerId, @NonNull String originalToolName) {
    }

    private final Map<String, ResolvedEntry> byExposedName = new LinkedHashMap<>();
    private final Map<SourceKey, String> bySourceKey = new LinkedHashMap<>();

    /**
     * 原子替换指定 {@code sourceOwnerId} 的全部工具注册，并返回已施加命名空间与真实来源的 {@link ToolExecutor} 列表。
     */
    @NonNull
    public synchronized List<ToolExecutor> replaceSource(
            @NonNull String sourceOwnerId,
            @NonNull ToolOrigin origin,
            @NonNull List<ToolExecutor> executors) {
        Objects.requireNonNull(sourceOwnerId, "sourceOwnerId");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(executors, "executors");
        String normalizedOwner = normalizeOwnerId(sourceOwnerId);
        removeSourceLocked(normalizedOwner);

        List<ToolExecutor> wrappedList = new ArrayList<>(executors.size());
        for (ToolExecutor executor : executors) {
            if (executor == null) {
                continue;
            }
            ResolvedEntry entry = registerSingleLocked(normalizedOwner, origin, executor);
            wrappedList.add(entry.wrappedExecutor());
        }
        return List.copyOf(wrappedList);
    }

    /**
     * 单独注册一个来源工具（若同源同名已存在则就地替换）。
     */
    @NonNull
    public synchronized ResolvedEntry register(
            @NonNull String sourceOwnerId,
            @NonNull ToolOrigin origin,
            @NonNull ToolExecutor executor) {
        Objects.requireNonNull(sourceOwnerId, "sourceOwnerId");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(executor, "executor");
        String normalizedOwner = normalizeOwnerId(sourceOwnerId);
        String originalName = executor.spec().name();
        SourceKey key = new SourceKey(normalizedOwner, originalName);
        String existingExposed = bySourceKey.remove(key);
        if (existingExposed != null) {
            byExposedName.remove(existingExposed);
        }
        return registerSingleLocked(normalizedOwner, origin, executor);
    }

    /**
     * 注销指定来源下的所有工具映射。
     */
    public synchronized int detachSource(@NonNull String sourceOwnerId) {
        Objects.requireNonNull(sourceOwnerId, "sourceOwnerId");
        return removeSourceLocked(normalizeOwnerId(sourceOwnerId));
    }

    /**
     * 按对外暴露的规范化工具名反查原始来源信息。
     */
    @Nullable
    public synchronized ResolvedEntry resolve(@NonNull String exposedName) {
        return byExposedName.get(Objects.requireNonNull(exposedName, "exposedName"));
    }

    /**
     * 按规范化工具名优先匹配；若未命中且仅存在唯一一个原始工具名（{@code originalToolName}）相等的注册条目，
     * 则安全回落到该唯一规范化条目（多源重名冲突时返回 {@code null} 杜绝误路由）。
     */
    @Nullable
    public synchronized ResolvedEntry resolveUnambiguous(@NonNull String requestedName) {
        Objects.requireNonNull(requestedName, "requestedName");
        ResolvedEntry exact = byExposedName.get(requestedName);
        if (exact != null) {
            return exact;
        }
        ResolvedEntry unique = null;
        for (ResolvedEntry entry : byExposedName.values()) {
            if (entry.originalToolName().equals(requestedName)) {
                if (unique != null) {
                    return null;
                }
                unique = entry;
            }
        }
        return unique;
    }

    /**
     * 按来源与原始工具名正向查找当前对外暴露的规范化工具名。
     */
    @Nullable
    public synchronized String findExposedName(
            @NonNull String sourceOwnerId,
            @NonNull String originalToolName) {
        Objects.requireNonNull(sourceOwnerId, "sourceOwnerId");
        Objects.requireNonNull(originalToolName, "originalToolName");
        return bySourceKey.get(new SourceKey(normalizeOwnerId(sourceOwnerId), originalToolName));
    }

    @NonNull
    public synchronized List<ToolPort.ToolSourceMapping> listAllMappings() {
        List<ToolPort.ToolSourceMapping> out = new ArrayList<>(byExposedName.size());
        for (ResolvedEntry entry : byExposedName.values()) {
            out.add(entry.toSourceMapping());
        }
        return List.copyOf(out);
    }

    /**
     * 计算工具在指定来源下的首选规范化名称（幂等：已具备规范前缀或来源带 {@code mcp:}/{@code ep:} 限定符时不会重复拼接）。
     */
    @NonNull
    public static String canonicalName(
            @NonNull ToolOrigin origin,
            @NonNull String sourceOwnerId,
            @NonNull String originalToolName) {
        String normalizedOwner = normalizeOwnerId(sourceOwnerId);
        String safeOwner = sanitizeSegment(stripOriginQualifier(origin, normalizedOwner));
        String safeTool = sanitizeSegment(originalToolName);
        return switch (origin) {
            case EXTERNAL_MCP -> {
                String prefix = "mcp__" + safeOwner + "__";
                yield safeTool.startsWith(prefix) ? safeTool : prefix + safeTool;
            }
            case HOST_ENDPOINT -> {
                String prefix = "ep__" + safeOwner + "__";
                yield safeTool.startsWith(prefix) ? safeTool : prefix + safeTool;
            }
            case BUILTIN_CORE, AGENT_PRIVATE -> originalToolName;
        };
    }

    @NonNull
    private static String stripOriginQualifier(@NonNull ToolOrigin origin, @NonNull String ownerId) {
        String current = ownerId.trim();
        while (true) {
            String lower = current.toLowerCase(Locale.ROOT);
            if (origin == ToolOrigin.EXTERNAL_MCP && lower.startsWith("mcp:")) {
                current = current.substring(4).trim();
            } else if (origin == ToolOrigin.HOST_ENDPOINT && lower.startsWith("ep:")) {
                current = current.substring(3).trim();
            } else if (origin == ToolOrigin.EXTERNAL_MCP && lower.startsWith("mcp__")) {
                current = current.substring(5).trim();
            } else if (origin == ToolOrigin.HOST_ENDPOINT && lower.startsWith("ep__")) {
                current = current.substring(4).trim();
            } else {
                break;
            }
        }
        return current.isEmpty() ? "global" : current;
    }

    @NonNull
    public static String sanitizeSegment(@NonNull String raw) {
        StringBuilder sb = new StringBuilder(raw.length());
        boolean prevUnderscore = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            boolean allowed = (c >= 'a' && c <= 'z')
                    || (c >= 'A' && c <= 'Z')
                    || (c >= '0' && c <= '9')
                    || c == '_'
                    || c == '-';
            if (allowed) {
                sb.append(c);
                prevUnderscore = false;
            } else if (!prevUnderscore) {
                sb.append('_');
                prevUnderscore = true;
            }
        }
        String result = sb.toString();
        while (result.startsWith("_") && result.length() > 1) {
            result = result.substring(1);
        }
        while (result.endsWith("_") && result.length() > 1) {
            result = result.substring(0, result.length() - 1);
        }
        return result.isEmpty() ? "default" : result;
    }

    @NonNull
    private ResolvedEntry registerSingleLocked(
            @NonNull String normalizedOwner,
            @NonNull ToolOrigin origin,
            @NonNull ToolExecutor executor) {
        ToolSpec originalSpec = executor.spec();
        String originalName = originalSpec.name();
        String baseExposed = canonicalName(origin, normalizedOwner, originalName);
        String uniqueExposed = allocateUniqueNameLocked(baseExposed, normalizedOwner, origin);

        ToolSpec wrappedSpec = new ToolSpec(
                uniqueExposed,
                originalSpec.description(),
                originalSpec.parametersJsonSchema(),
                originalSpec.category(),
                originalSpec.executionClass(),
                originalSpec.annotations(),
                origin,
                originalSpec.riskTier(),
                originalSpec.timeoutMs(),
                originalSpec.requiredModelCapabilities(),
                originalSpec.displayName(),
                originalSpec.outputSchemaJson(),
                originalSpec.retryableOnTransient());
        ToolExecutor wrapped = new NamespacedToolExecutor(wrappedSpec, executor);

        ResolvedEntry entry = new ResolvedEntry(
                uniqueExposed, normalizedOwner, origin, originalName, wrapped, executor);
        byExposedName.put(uniqueExposed, entry);
        bySourceKey.put(new SourceKey(normalizedOwner, originalName), uniqueExposed);
        return entry;
    }

    @NonNull
    private String allocateUniqueNameLocked(
            @NonNull String candidate,
            @NonNull String normalizedOwner,
            @NonNull ToolOrigin origin) {
        if (!byExposedName.containsKey(candidate)) {
            return candidate;
        }
        // BUILTIN / AGENT_PRIVATE 若与已有同名冲突，先尝试带 owner 前缀隔离
        if (origin == ToolOrigin.BUILTIN_CORE || origin == ToolOrigin.AGENT_PRIVATE) {
            String ownerPrefixed = sanitizeSegment(normalizedOwner) + "__" + sanitizeSegment(candidate);
            if (!byExposedName.containsKey(ownerPrefixed)) {
                return ownerPrefixed;
            }
            candidate = ownerPrefixed;
        }
        int suffix = 2;
        while (byExposedName.containsKey(candidate + "__" + suffix)) {
            suffix++;
        }
        return candidate + "__" + suffix;
    }

    private int removeSourceLocked(@NonNull String normalizedOwner) {
        List<String> toRemoveExposed = new ArrayList<>();
        List<SourceKey> toRemoveKeys = new ArrayList<>();
        for (Map.Entry<String, ResolvedEntry> pair : byExposedName.entrySet()) {
            ResolvedEntry e = pair.getValue();
            if (e.sourceOwnerId().equals(normalizedOwner)) {
                toRemoveExposed.add(pair.getKey());
                toRemoveKeys.add(new SourceKey(e.sourceOwnerId(), e.originalToolName()));
            }
        }
        for (String exp : toRemoveExposed) {
            byExposedName.remove(exp);
        }
        for (SourceKey key : toRemoveKeys) {
            bySourceKey.remove(key);
        }
        return toRemoveExposed.size();
    }

    @NonNull
    private static String normalizeOwnerId(@NonNull String raw) {
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? "global" : trimmed;
    }

    private static final class NamespacedToolExecutor implements ToolExecutor {
        private final ToolSpec wrappedSpec;
        private final ToolExecutor delegate;

        NamespacedToolExecutor(@NonNull ToolSpec wrappedSpec, @NonNull ToolExecutor delegate) {
            this.wrappedSpec = wrappedSpec;
            this.delegate = delegate;
        }

        @NonNull
        @Override
        public ToolSpec spec() {
            return wrappedSpec;
        }

        @Override
        public void execute(
                @NonNull ToolInvocationContext context,
                @NonNull String argumentsJson,
                @NonNull Consumer<ToolOutcome> callback) {
            delegate.execute(context, argumentsJson, callback);
        }
    }
}
