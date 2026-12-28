package com.ggec.iot.provider.biz_agent;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.model.AiToolSpec;
import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.yovo.biz_agent.api.ExtensionApi;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.ToolExecutor;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 包私有外设工具生命周期协调器（独立于实时通话会话，按 {@code endpointId} 命名空间严格隔离）：
 * 将设备声明的四维 {@link AiToolSpec} 翻译为 `:biz_agent` 四维 {@link ToolSpec}（{@link ToolOrigin#HOST_ENDPOINT}）。
 */
final class DeviceToolRegistrar {

    private final ExtensionApi extensions;
    private final Set<String> activeOwners = new HashSet<>();

    DeviceToolRegistrar(@NonNull ExtensionApi extensions) {
        this.extensions = Objects.requireNonNull(extensions, "extensions");
    }

    synchronized void syncEndpointTools(@NonNull AgentEndpointPort endpoint) {
        Objects.requireNonNull(endpoint, "endpoint");
        String ownerId = endpoint.endpointId();
        List<AiToolSpec> declared = endpoint.isConnected() ? endpoint.tools() : List.of();
        if (declared.isEmpty()) {
            clearEndpoint(ownerId);
            return;
        }
        List<ToolExecutor> executors = new ArrayList<>(declared.size());
        for (AiToolSpec spec : declared) {
            Set<ModelCapability> requiredCaps = EnumSet.of(ModelCapability.TOOL_CALLING);
            if (spec.requiresVision()) {
                requiredCaps.add(ModelCapability.VISION_IMAGE);
            }
            ToolAnnotations annotations = new ToolAnnotations(
                    spec.riskTier() == AiToolSpec.RiskTier.READ_ONLY,
                    spec.destructive(),
                    spec.idempotent(),
                    spec.openWorld());
            ToolSpec sdkSpec = new ToolSpec(
                    spec.name(),
                    spec.description(),
                    spec.parametersJson(),
                    mapCategory(spec.category()),
                    mapExecutionClass(spec.executionClass()),
                    annotations,
                    ToolOrigin.HOST_ENDPOINT,
                    mapRiskTier(spec.riskTier()),
                    spec.timeoutMs(),
                    requiredCaps);
            executors.add(new ToolExecutor() {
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
                            String code = result.errorCode() != null && !result.errorCode().isBlank()
                                    ? result.errorCode() : "DEVICE_TOOL_ERR";
                            String msg = result.errorMessage() != null && !result.errorMessage().isBlank()
                                    ? result.errorMessage() : "Device tool execution failed";
                            callback.accept(new ToolOutcome.Failure(code, msg));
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
            });
        }
        activeOwners.add(ownerId);
        extensions.registerTools(ownerId, executors);
    }

    synchronized void clearEndpoint(@NonNull String endpointId) {
        activeOwners.remove(endpointId);
        extensions.unregisterToolsByOwner(endpointId);
    }

    synchronized void clearAll() {
        for (String owner : List.copyOf(activeOwners)) {
            extensions.unregisterToolsByOwner(owner);
        }
        activeOwners.clear();
    }

    @NonNull
    private static ToolCategory mapCategory(@NonNull AiToolSpec.Category category) {
        return switch (category) {
            case MEDIA_PERCEPTION -> ToolCategory.MEDIA_PERCEPTION;
            case ENDPOINT_TELEMETRY -> ToolCategory.ENDPOINT_TELEMETRY;
            case ENDPOINT_CONTROL -> ToolCategory.ENDPOINT_CONTROL;
            case PERSONAL_DATA -> ToolCategory.PERSONAL_DATA;
            case EXTERNAL_SERVICE -> ToolCategory.EXTERNAL_SERVICE;
        };
    }

    @NonNull
    private static ToolExecutionClass mapExecutionClass(@NonNull AiToolSpec.ExecutionClass cls) {
        return switch (cls) {
            case REFLEX_INLINE -> ToolExecutionClass.REFLEX_INLINE;
            case INTERACTIVE_TURN -> ToolExecutionClass.INTERACTIVE_TURN;
            case ASYNC_BACKGROUND -> ToolExecutionClass.ASYNC_BACKGROUND;
        };
    }

    @NonNull
    private static ToolRiskTier mapRiskTier(@NonNull AiToolSpec.RiskTier tier) {
        return switch (tier) {
            case READ_ONLY -> ToolRiskTier.TIER_0_READ_ONLY;
            case STATE_MUTATING -> ToolRiskTier.TIER_1_STATE_MUTATING;
            case HIGH_RISK -> ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL;
        };
    }
}
