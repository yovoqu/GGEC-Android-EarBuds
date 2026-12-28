package com.yovo.biz_agent.internal.kernel.runtime;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.spi.ResourceProvider;
import com.yovo.biz_agent.internal.port.ResourceRegistry;
import com.yovo.biz_agent.model.tool.ResourceDescriptor;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;

/** MCP Resources 注册中心实现（按 URI 动态分发读取）。 */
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
        }
        return List.copyOf(out);
    }

    @Override
    public void read(@NonNull String uri, @NonNull ResourceProvider.ResourceCallback callback) {
        for (ResourceProvider p : providers) {
            for (ResourceDescriptor d : p.listResources()) {
                if (d.uri().equals(uri)) {
                    p.read(uri, callback);
                    return;
                }
            }
        }
        // 支持 RFC 6570 模板资源提供方（例如 McpResourceBridge）：精确表未命中时按序探测可匹配的模板源
        List<ResourceProvider> snapshot = new ArrayList<>(providers);
        tryTemplateProviders(snapshot, 0, uri, callback);
    }

    private static void tryTemplateProviders(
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
            public void onResult(@NonNull List<com.yovo.biz_agent.model.session.ContentPart> parts) {
                callback.onResult(parts);
            }

            @Override
            public void onError(@NonNull String message) {
                tryTemplateProviders(providers, index + 1, uri, callback);
            }
        });
    }
}
