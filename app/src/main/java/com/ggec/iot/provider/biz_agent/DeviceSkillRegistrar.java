package com.ggec.iot.provider.biz_agent;

import androidx.annotation.NonNull;

import com.ggec.iot.domain.ai.model.AiToolSpec;
import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.ggec.iot.domain.device.skill.DomainDeviceSkill;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.ExtensionApi;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.tool.ResourceDescriptor;
import com.yovo.biz_agent.model.tool.SkillDescriptor;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.ResourceProvider;
import com.yovo.biz_agent.spi.ToolExecutor;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;

/**
 * 统一设备技能（Device Skill）与四维工具生命周期协调器（替代旧版 {@code DeviceToolRegistrar}）：
 * <ul>
 *   <li>按 {@code endpointId} 命名空间动态注册/卸载各连接设备的四维可执行工具（{@link ToolOrigin#HOST_ENDPOINT}）；</li>
 *   <li>同步将设备 Biz 模块封装的 {@link DomainDeviceSkill}（设备简介、能力清单与 {@code SKILL.md}）
 *       注册至 {@link ExtensionApi#registerSkill} 与实时只读资源 {@value #SKILLS_RESOURCE_URI}；</li>
 *   <li>当设备连接/断开时自动热更新活会话的工具清单与设备能力上下文，零设备硬编码。</li>
 * </ul>
 */
final class DeviceSkillRegistrar {

    static final String SKILLS_RESOURCE_URI = "resource://endpoint/skills";

    private final ExtensionApi extensions;
    private final Map<String, DomainDeviceSkill.Snapshot> connectedSkills = new LinkedHashMap<>();
    private final Map<String, AgentSubscription> skillSubscriptions = new LinkedHashMap<>();
    private final AgentSubscription resourceSubscription;

    DeviceSkillRegistrar(@NonNull ExtensionApi extensions) {
        this.extensions = Objects.requireNonNull(extensions, "extensions");
        this.resourceSubscription = this.extensions.registerResource(new ConnectedDeviceSkillsResource());
    }

    synchronized void syncEndpoint(@NonNull AgentEndpointPort endpoint) {
        Objects.requireNonNull(endpoint, "endpoint");
        String ownerId = endpoint.endpointId();
        if (!endpoint.isConnected()) {
            clearEndpoint(ownerId);
            return;
        }
        DomainDeviceSkill skill = endpoint.deviceSkill();
        DomainDeviceSkill.Snapshot skillSnapshot = skill != null ? skill.describe() : null;
        List<AiToolSpec> declared = skillSnapshot != null ? skillSnapshot.operations() : endpoint.tools();

        // 1. 先刷新技能元数据与资源视图（在 registerTools 触发 live session.update 之前保证最新）
        unregisterSkillSubLocked(ownerId);
        if (skillSnapshot != null) {
            connectedSkills.put(ownerId, skillSnapshot);
            SkillDescriptor descriptor = new SkillDescriptor(
                    skillSnapshot.skillId(),
                    skillSnapshot.displayName(),
                    skillSnapshot.summary(),
                    Set.of("device", skillSnapshot.deviceCategory()),
                    List.of(SKILLS_RESOURCE_URI));
            skillSubscriptions.put(ownerId, extensions.registerSkill(descriptor, skillSnapshot.skillMarkdown()));
        } else {
            connectedSkills.remove(ownerId);
        }

        // 2. 原子替换该设备命名空间的四维可执行工具集
        if (declared.isEmpty()) {
            extensions.unregisterToolsByOwner(ownerId);
            return;
        }
        List<ToolExecutor> executors = new ArrayList<>(declared.size());
        for (AiToolSpec spec : declared) {
            executors.add(toToolExecutor(endpoint, spec));
        }
        extensions.registerTools(ownerId, executors);
    }

    synchronized void clearEndpoint(@NonNull String endpointId) {
        connectedSkills.remove(endpointId);
        unregisterSkillSubLocked(endpointId);
        extensions.unregisterToolsByOwner(endpointId);
    }

    synchronized void clearAll() {
        for (String owner : List.copyOf(connectedSkills.keySet())) {
            unregisterSkillSubLocked(owner);
            extensions.unregisterToolsByOwner(owner);
        }
        for (String owner : List.copyOf(skillSubscriptions.keySet())) {
            unregisterSkillSubLocked(owner);
            extensions.unregisterToolsByOwner(owner);
        }
        connectedSkills.clear();
        resourceSubscription.cancel();
    }

    private void unregisterSkillSubLocked(@NonNull String ownerId) {
        AgentSubscription old = skillSubscriptions.remove(ownerId);
        if (old != null) {
            old.cancel();
        }
    }

    @NonNull
    private String buildConnectedSkillsContext() {
        List<DomainDeviceSkill.Snapshot> snapshots;
        synchronized (this) {
            if (connectedSkills.isEmpty()) {
                return "Connected Personal Hardware Skills: None currently connected.";
            }
            snapshots = List.copyOf(connectedSkills.values());
        }
        StringBuilder sb = new StringBuilder(512);
        sb.append("Connected Personal Hardware Skills (live, authoritative):\n");
        for (DomainDeviceSkill.Snapshot snap : snapshots) {
            sb.append(snap.compactPromptSummary()).append('\n');
        }
        sb.append("Invoke the listed tools directly when the user asks to see, check status, or adjust settings on these devices.");
        return sb.toString().trim();
    }

    private final class ConnectedDeviceSkillsResource implements ResourceProvider {

        private final List<ResourceDescriptor> descriptors = List.of(new ResourceDescriptor(
                SKILLS_RESOURCE_URI,
                "Connected Device Skills",
                "Live summary of connected embedded hardware devices, their capabilities, and registered skill operations.",
                "text/markdown"));

        @NonNull
        @Override
        public List<ResourceDescriptor> listResources() {
            return descriptors;
        }

        @Override
        public void read(@NonNull String uri, @NonNull ResourceCallback callback) {
            if (!SKILLS_RESOURCE_URI.equals(uri)) {
                callback.onError("Unknown resource URI: " + uri);
                return;
            }
            callback.onResult(List.of(new ContentPart.Text(buildConnectedSkillsContext())));
        }
    }

    @NonNull
    private static ToolExecutor toToolExecutor(
            @NonNull AgentEndpointPort endpoint,
            @NonNull AiToolSpec spec) {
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
        return new ToolExecutor() {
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
                                ? result.errorCode() : "DEVICE_SKILL_ERR";
                        String msg = result.errorMessage() != null && !result.errorMessage().isBlank()
                                ? result.errorMessage() : "Device skill execution failed";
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
        };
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
