package com.ggec.iot.provider.biz_agent;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.model.AiToolSpec;
import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.ExtensionApi;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.ToolExecutor;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 包私有外设工具动态注册器：将已连接 {@link DeviceAiPort} 的能力动态挂载至 `:biz_agent` 扩展面。
 */
final class DeviceToolRegistrar {

    private final ExtensionApi extensions;
    private final List<AgentSubscription> activeSubs = new ArrayList<>();

    DeviceToolRegistrar(@NonNull ExtensionApi extensions) {
        this.extensions = Objects.requireNonNull(extensions, "extensions");
    }

    synchronized void bindToolsFor(@NonNull AgentEndpointPort endpoint) {
        clear();
        for (AiToolSpec spec : endpoint.tools()) {
            ToolSpec sdkSpec = new ToolSpec(
                    spec.name(),
                    spec.description(),
                    spec.parametersJson(),
                    Set.of("vision", "external"),
                    ToolRiskTier.TIER_1_STATE_MUTATING,
                    6_000L);
            activeSubs.add(extensions.registerTool(new ToolExecutor() {
                @NonNull
                @Override
                public ToolSpec spec() {
                    return sdkSpec;
                }

                @Override
                public void execute(
                        @NonNull ToolInvocationContext context,
                        @NonNull String argumentsJson,
                        @NonNull Consumer<ToolOutcome> callback) {
                    endpoint.executeTool(spec.name(), argumentsJson, result -> {
                        if (!result.ok()) {
                            callback.accept(new ToolOutcome.Failure("DEVICE_TOOL_ERR", result.outputJson()));
                            return;
                        }
                        List<ContentPart> atts = result.hasImage() && result.imageBytes() != null
                                ? List.of(new ContentPart.Image(
                                result.imageBytes(),
                                result.imageMimeType() != null ? result.imageMimeType() : "image/jpeg",
                                System.currentTimeMillis()))
                                : List.of();
                        callback.accept(new ToolOutcome.Respond(result.outputJson(), atts));
                    });
                }
            }));
        }
    }

    synchronized void clear() {
        for (AgentSubscription sub : activeSubs) {
            sub.cancel();
        }
        activeSubs.clear();
    }
}
