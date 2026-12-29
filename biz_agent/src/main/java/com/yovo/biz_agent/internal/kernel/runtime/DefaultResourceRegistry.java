package com.yovo.biz_agent.internal.kernel.runtime;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.kernel.mcp.McpResourceBridge;
import com.yovo.biz_agent.internal.port.ResourceRegistry;
import com.yovo.biz_agent.model.mcp.McpResourceTemplate;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.tool.ResourceDescriptor;
import com.yovo.biz_agent.spi.ResourceProvider;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

/** MCP Resources 注册中心实现（按 URI 与 RFC 6570 模板动态分发读取，保留真实网络/鉴权错误）。 */
public final class DefaultResourceRegistry implements ResourceRegistry {

    private final CopyOnWriteArrayList<ResourceProvider> providers = new CopyOnWriteArrayList<>();

    @NonNull
    @Override
    public AgentSubscription register(@NonNull ResourceProvider provider) {
        Objects.requireNonNull(provider, "provider");
        providers.addIfAbsent(provider);
        return () -> providers.remove(provider);
    }

    @NonNull
    @Override
    public List<ResourceDescriptor> listAll() {
        List<ResourceDescriptor> out = new ArrayList<>();
        for (ResourceProvider p : providers) {
            out.addAll(p.listResources());
            if (p instanceof McpResourceBridge mcpBridge) {
                for (McpResourceTemplate tpl : mcpBridge.listResourceTemplates()) {
                    out.add(new ResourceDescriptor(
                            tpl.uriTemplate(), tpl.name(), tpl.description(), tpl.mimeType()));
                }
            }
        }
        return List.copyOf(out);
    }

    /** 列出所有已注册 MCP 资源提供方声明的 RFC 6570 模板元数据。 */
    @NonNull
    public List<McpResourceTemplate> listTemplates() {
        List<McpResourceTemplate> out = new ArrayList<>();
        for (ResourceProvider p : providers) {
            if (p instanceof McpResourceBridge mcpBridge) {
                out.addAll(mcpBridge.listResourceTemplates());
            }
        }
        return List.copyOf(out);
    }

    @Override
    public void read(@NonNull String uri, @NonNull ResourceProvider.ResourceCallback callback) {
        Objects.requireNonNull(uri, "uri");
        Objects.requireNonNull(callback, "callback");
        // 1. 精确 URI 命中直接分发并透传真实错误
        for (ResourceProvider p : providers) {
            for (ResourceDescriptor d : p.listResources()) {
                if (d.uri().equals(uri)) {
                    p.read(uri, callback);
                    return;
                }
            }
        }
        // 2. 支持 RFC 6570 模板资源提供方（例如 McpResourceBridge）：一旦模板匹配，真实读取错误直接透传
        for (ResourceProvider p : providers) {
            if (p instanceof McpResourceBridge mcpBridge && mcpBridge.canHandle(uri)) {
                mcpBridge.read(uri, callback);
                return;
            }
        }
        // 3. 其他未知模板实现按序探测：仅在 "not found / not matched" 时继续探测，网络/鉴权等真实错误立即透传
        List<ResourceProvider> snapshot = new ArrayList<>();
        for (ResourceProvider p : providers) {
            if (!(p instanceof McpResourceBridge)) {
                snapshot.add(p);
            }
        }
        tryFallbackProviders(snapshot, 0, uri, callback);
    }

    private static void tryFallbackProviders(
            @NonNull List<ResourceProvider> providers,
            int index,
            @NonNull String uri,
            @NonNull ResourceProvider.ResourceCallback callback) {
        if (index >= providers.size()) {
            callback.onError("Resource not found: " + uri);
            return;
        }
        providers.get(index).read(uri, new ResourceProvider.ResourceCallback() {
            @Override
            public void onResult(@NonNull List<ContentPart> parts) {
                callback.onResult(parts);
            }

            @Override
            public void onError(@NonNull String message) {
                if (isNotFoundError(message)) {
                    tryFallbackProviders(providers, index + 1, uri, callback);
                } else {
                    callback.onError(message);
                }
            }
        });
    }

    private static boolean isNotFoundError(@NonNull String message) {
        String lower = message.toLowerCase(java.util.Locale.ROOT);
        return lower.contains("not found") || lower.contains("not matched") || lower.contains("unknown resource");
    }
}
