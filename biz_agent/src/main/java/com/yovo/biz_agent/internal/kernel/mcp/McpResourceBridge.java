package com.yovo.biz_agent.internal.kernel.mcp;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.model.mcp.McpResourceDefinition;
import com.yovo.biz_agent.model.mcp.McpResourceTemplate;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.tool.ResourceDescriptor;
import com.yovo.biz_agent.spi.TemplateResourceProvider;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;

/**
 * MCP Resources 桥接器（实现平台 {@link TemplateResourceProvider}）：
 * <ul>
 *   <li>整合精确 URI 资源清单与 RFC 6570 Level 1–4 模板匹配及展开；</li>
 *   <li>内置 {@link McpResourceCache}（LRU + TTL）减少弱网重复拉取；</li>
 *   <li>服务端支持 {@code resources.subscribe} 时自动订阅变更，收到 {@code notifications/resources/updated} 立即失效缓存。</li>
 * </ul>
 */
public final class McpResourceBridge implements TemplateResourceProvider {

    private static final String TAG = "McpResourceBridge";

    public interface RemoteResourceClient {
        @NonNull
        CompletableFuture<List<ContentPart>> readResource(@NonNull String uri);

        @NonNull
        CompletableFuture<Void> subscribeResource(@NonNull String uri);

        @NonNull
        CompletableFuture<Void> unsubscribeResource(@NonNull String uri);
    }

    private record CompiledTemplate(
            @NonNull McpResourceTemplate definition,
            @NonNull Rfc6570UriTemplateMatcher matcher) {
    }

    private final String serverId;
    private final McpResourceCache cache;
    private final AgentLogger logger;

    private final Object lock = new Object();
    private final Map<String, McpResourceDefinition> exactResources = new LinkedHashMap<>();
    private final List<CompiledTemplate> templates = new ArrayList<>();
    private final Set<String> subscribedUris = ConcurrentHashMap.newKeySet();

    @Nullable
    private volatile RemoteResourceClient remoteClient;
    private volatile boolean subscribeSupported;

    public McpResourceBridge(@NonNull String serverId, @NonNull AgentClock clock, @NonNull AgentLogger logger) {
        this(serverId, new McpResourceCache(clock), logger);
    }

    public McpResourceBridge(
            @NonNull String serverId,
            @NonNull McpResourceCache cache,
            @NonNull AgentLogger logger) {
        this.serverId = Objects.requireNonNull(serverId, "serverId");
        this.cache = Objects.requireNonNull(cache, "cache");
        this.logger = Objects.requireNonNull(logger, "logger");
    }

    public void syncCatalog(
            @NonNull List<McpResourceDefinition> resources,
            @NonNull List<McpResourceTemplate> resourceTemplates,
            boolean subscribeSupported,
            @NonNull RemoteResourceClient client) {
        Objects.requireNonNull(resources, "resources");
        Objects.requireNonNull(resourceTemplates, "resourceTemplates");
        Objects.requireNonNull(client, "client");

        List<CompiledTemplate> compiled = new ArrayList<>(resourceTemplates.size());
        for (McpResourceTemplate tpl : resourceTemplates) {
            try {
                compiled.add(new CompiledTemplate(tpl, Rfc6570UriTemplateMatcher.compile(tpl.uriTemplate())));
            } catch (IllegalArgumentException ex) {
                logger.w(TAG, "Skipping invalid RFC 6570 resource template '" + tpl.uriTemplate()
                        + "' on server=" + serverId + ": " + ex.getMessage());
            }
        }

        synchronized (lock) {
            exactResources.clear();
            for (McpResourceDefinition def : resources) {
                exactResources.put(def.uri(), def);
            }
            templates.clear();
            templates.addAll(compiled);
        }
        this.subscribeSupported = subscribeSupported;
        this.remoteClient = client;
        this.cache.clear();
    }

    /** 收到 {@code notifications/resources/updated} 时立即失效该 URI 缓存。 */
    public void onResourceUpdated(@NonNull String uri) {
        Objects.requireNonNull(uri, "uri");
        cache.invalidate(uri);
        logger.d(TAG, "Invalidated cached resource uri=" + uri + " server=" + serverId);
    }

    /** 断线或移除 Server 时主动取消已订阅资源并清空全部目录与缓存。 */
    public void clear() {
        RemoteResourceClient client = remoteClient;
        List<String> urisToUnsubscribe = new ArrayList<>(subscribedUris);
        subscribedUris.clear();
        if (client != null && !urisToUnsubscribe.isEmpty()) {
            for (String uri : urisToUnsubscribe) {
                try {
                    client.unsubscribeResource(uri).exceptionally(ex -> {
                        logger.d(TAG, "Ignored unsubscribe error on clear uri=" + uri + ": " + ex.getMessage());
                        return null;
                    });
                } catch (RuntimeException ex) {
                    logger.d(TAG, "Ignored unsubscribe exception on clear uri=" + uri + ": " + ex.getMessage());
                }
            }
        }
        synchronized (lock) {
            exactResources.clear();
            templates.clear();
        }
        cache.clear();
        remoteClient = null;
        subscribeSupported = false;
    }

    /** 检查该桥接器是否可处理指定 URI（精确命中或任意 RFC 6570 模板命中）。 */
    @Override
    public boolean canHandle(@NonNull String uri) {
        Objects.requireNonNull(uri, "uri");
        synchronized (lock) {
            if (exactResources.containsKey(uri)) {
                return true;
            }
            for (CompiledTemplate tpl : templates) {
                if (tpl.matcher().matches(uri)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 若 URI 命中某 RFC 6570 模板，返回提取出的模板变量映射，否则返回 null。 */
    @Nullable
    @Override
    public Map<String, String> matchTemplateVariables(@NonNull String uri) {
        Objects.requireNonNull(uri, "uri");
        synchronized (lock) {
            for (CompiledTemplate tpl : templates) {
                Map<String, String> vars = tpl.matcher().match(uri);
                if (vars != null) {
                    return vars;
                }
            }
        }
        return null;
    }

    @Nullable
    @Override
    public String expandTemplate(@NonNull String uriTemplate, @NonNull Map<String, String> variables) {
        Objects.requireNonNull(uriTemplate, "uriTemplate");
        Objects.requireNonNull(variables, "variables");
        synchronized (lock) {
            for (CompiledTemplate tpl : templates) {
                if (tpl.definition().uriTemplate().equals(uriTemplate)) {
                    return tpl.matcher().expand(variables);
                }
            }
        }
        return null;
    }

    @NonNull
    public List<McpResourceDefinition> listResourceDefinitions() {
        synchronized (lock) {
            return List.copyOf(new ArrayList<>(exactResources.values()));
        }
    }

    @NonNull
    @Override
    public List<McpResourceTemplate> listResourceTemplates() {
        synchronized (lock) {
            List<McpResourceTemplate> out = new ArrayList<>(templates.size());
            for (CompiledTemplate tpl : templates) {
                out.add(tpl.definition());
            }
            return List.copyOf(out);
        }
    }

    @NonNull
    public Set<String> subscribedUris() {
        return Set.copyOf(subscribedUris);
    }

    @NonNull
    public CompletableFuture<List<ContentPart>> readAsync(@NonNull String uri) {
        Objects.requireNonNull(uri, "uri");
        List<ContentPart> cached = cache.get(uri);
        if (cached != null) {
            return CompletableFuture.completedFuture(cached);
        }

        RemoteResourceClient client = remoteClient;
        if (client == null) {
            return McpFutures.failed(
                    new IllegalStateException("MCP server '" + serverId + "' is not connected"));
        }

        if (!canHandle(uri)) {
            return McpFutures.failed(
                    new IllegalArgumentException("Resource URI not matched on server '" + serverId + "': " + uri));
        }

        return client.readResource(uri).thenApply(parts -> {
            List<ContentPart> copy = List.copyOf(parts);
            cache.put(uri, copy);
            if (subscribeSupported && subscribedUris.add(uri)) {
                client.subscribeResource(uri).exceptionally(ex -> {
                    subscribedUris.remove(uri);
                    logger.w(TAG, "Failed to subscribe MCP resource uri=" + uri + ": " + ex.getMessage());
                    return null;
                });
            }
            return copy;
        });
    }

    @NonNull
    @Override
    public List<ResourceDescriptor> listResources() {
        synchronized (lock) {
            List<ResourceDescriptor> out = new ArrayList<>(exactResources.size());
            for (McpResourceDefinition def : exactResources.values()) {
                out.add(new ResourceDescriptor(def.uri(), def.name(), def.description(), def.mimeType()));
            }
            return List.copyOf(out);
        }
    }

    @Override
    public void read(@NonNull String uri, @NonNull ResourceCallback callback) {
        Objects.requireNonNull(uri, "uri");
        Objects.requireNonNull(callback, "callback");
        readAsync(uri).whenComplete((parts, error) -> {
            if (error != null) {
                Throwable cause = error.getCause() != null ? error.getCause() : error;
                callback.onError(cause.getMessage() != null ? cause.getMessage() : "Resource read failed");
                return;
            }
            callback.onResult(parts);
        });
    }
}
