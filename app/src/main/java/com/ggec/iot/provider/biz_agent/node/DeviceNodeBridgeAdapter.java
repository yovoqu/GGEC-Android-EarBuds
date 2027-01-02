package com.ggec.iot.provider.biz_agent.node;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.domain.ai.model.AiToolError;
import com.ggec.iot.domain.ai.model.AiToolMediaAttachment;
import com.ggec.iot.domain.ai.model.AiToolSpec;
import com.ggec.iot.domain.device.port.AgentEndpointPort;
import com.ggec.iot.domain.device.skill.DomainDeviceSkill;
import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.api.EndpointContracts;
import com.yovo.biz_agent.api.ExtensionApi;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.tool.ResourceDescriptor;
import com.yovo.biz_agent.model.tool.SkillDescriptor;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolError;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolInvocationContext;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.ResourceProvider;
import com.yovo.biz_agent.spi.ToolExecutor;

import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 设备节点工具与 {@code SKILL.md} 生命周期桥接适配器：
 * <ul>
 *   <li>严格按 {@link DomainDeviceSkill.Snapshot#contentHash()}（无技能描述的回退节点按工具列表签名）去重，
 *       杜绝 VAD / 环境流高频事件触发重复注册与 {@code session.update} 风暴；</li>
 *   <li>先完成技能摘要与动态技能注册，再触发 {@code registerTools}，消除实时会话读取 {@code resource://endpoint/skills} 的竞态窗口；</li>
 *   <li>在 {@link EndpointContracts#SKILLS_RESOURCE_URI} 中同时发布在线可用端点与已知离线端点的权威拓扑，防模型对离线设备幻觉应答；</li>
 *   <li>完整透传 {@code displayName / outputSchemaJson / retryableOnTransient}、结构化 {@link ToolError}、
 *       {@code modelGuidance / displaySummary} 及原始全质量多模态附件（由通道网关按需压缩）。</li>
 * </ul>
 */
public final class DeviceNodeBridgeAdapter {

    public static final String SKILLS_RESOURCE_URI = EndpointContracts.SKILLS_RESOURCE_URI;

    private final ExtensionApi extensions;
    private final SessionImageRefRegistry imageRefRegistry;
    private final Map<String, AgentEndpointPort> knownEndpoints = new LinkedHashMap<>();
    private final Map<String, DomainDeviceSkill.Snapshot> connectedSkills = new LinkedHashMap<>();
    private final Map<String, String> alignedPromptSummaries = new LinkedHashMap<>();
    private final Map<String, String> registeredFingerprints = new LinkedHashMap<>();
    private final Map<String, AgentSubscription> skillSubscriptions = new LinkedHashMap<>();
    private final Set<String> registeredToolOwners = new LinkedHashSet<>();
    private final Set<String> connectedEndpointIds = new LinkedHashSet<>();
    private final AgentSubscription resourceSubscription;

    public DeviceNodeBridgeAdapter(@NonNull ExtensionApi extensions) {
        this(extensions, List.of(), new SessionImageRefRegistry());
    }

    public DeviceNodeBridgeAdapter(
            @NonNull ExtensionApi extensions,
            @NonNull List<AgentEndpointPort> registeredEndpoints) {
        this(extensions, registeredEndpoints, new SessionImageRefRegistry());
    }

    public DeviceNodeBridgeAdapter(
            @NonNull ExtensionApi extensions,
            @NonNull List<AgentEndpointPort> registeredEndpoints,
            @NonNull SessionImageRefRegistry imageRefRegistry) {
        this.extensions = Objects.requireNonNull(extensions, "extensions");
        this.imageRefRegistry = Objects.requireNonNull(imageRefRegistry, "imageRefRegistry");
        Objects.requireNonNull(registeredEndpoints, "registeredEndpoints");
        for (AgentEndpointPort endpoint : registeredEndpoints) {
            if (endpoint != null) {
                knownEndpoints.put(endpoint.endpointId(), endpoint);
                if (endpoint.isConnected()) {
                    connectedEndpointIds.add(endpoint.endpointId());
                }
            }
        }
        this.resourceSubscription = this.extensions.registerResource(new ConnectedDeviceSkillsResource());
    }

    @NonNull
    public SessionImageRefRegistry imageRefRegistry() {
        return imageRefRegistry;
    }

    public synchronized void syncEndpoint(@NonNull AgentEndpointPort endpoint) {
        Objects.requireNonNull(endpoint, "endpoint");
        String ownerId = endpoint.endpointId();
        knownEndpoints.put(ownerId, endpoint);
        if (!endpoint.isConnected()) {
            clearEndpoint(ownerId);
            return;
        }
        connectedEndpointIds.add(ownerId);
        DomainDeviceSkill skill = endpoint.deviceSkill();
        DomainDeviceSkill.Snapshot skillSnapshot = skill != null ? skill.describe() : null;
        List<AiToolSpec> declared = skillSnapshot != null ? skillSnapshot.operations() : endpoint.tools();
        String fingerprint = skillSnapshot != null
                ? "skill:" + skillSnapshot.contentHash()
                : "tools:" + toolListFingerprint(declared);

        // 指纹完全一致说明技能文档与工具契约均未变更，直接跳过避免无谓 session.update 风暴。
        if (fingerprint.equals(registeredFingerprints.get(ownerId))) {
            return;
        }

        // 先更新在线技能状态并注册 3 参动态技能，确保随后 registerTools 触发 onToolsChanged() 时
        // resource://endpoint/skills 与 SkillPort 已经处于最新状态。
        unregisterSkillSubLocked(ownerId);
        if (skillSnapshot != null) {
            connectedSkills.put(ownerId, skillSnapshot);
            String alignedMarkdown = alignToolNamesWithCanonical(
                    ownerId, skillSnapshot.skillMarkdown(), declared);
            String alignedSummary = alignToolNamesWithCanonical(
                    ownerId, skillSnapshot.compactPromptSummary(), declared);
            alignedPromptSummaries.put(ownerId, alignedSummary);
            SkillDescriptor descriptor = new SkillDescriptor(
                    skillSnapshot.skillId(),
                    skillSnapshot.displayName(),
                    skillSnapshot.summary(),
                    Set.of("device", skillSnapshot.deviceCategory()),
                    List.of(SKILLS_RESOURCE_URI));
            skillSubscriptions.put(ownerId, extensions.registerSkill(ownerId, descriptor, alignedMarkdown));
        } else {
            connectedSkills.remove(ownerId);
            if (!declared.isEmpty()) {
                alignedPromptSummaries.put(ownerId, buildFallbackConnectedSummary(ownerId, endpoint, declared));
            } else {
                alignedPromptSummaries.remove(ownerId);
            }
        }
        registeredFingerprints.put(ownerId, fingerprint);

        if (declared.isEmpty()) {
            if (registeredToolOwners.remove(ownerId)) {
                extensions.unregisterToolsByOwner(ownerId);
            }
        } else {
            List<ToolExecutor> executors = new ArrayList<>(declared.size());
            for (AiToolSpec spec : declared) {
                executors.add(toToolExecutor(endpoint, spec));
            }
            registeredToolOwners.add(ownerId);
            extensions.registerTools(ownerId, executors);
        }
    }

    public synchronized void clearEndpoint(@NonNull String endpointId) {
        Objects.requireNonNull(endpointId, "endpointId");
        // 保留 knownEndpoints 中的设备登记，使其立即进入「已知离线端点」拓扑清单。
        connectedEndpointIds.remove(endpointId);
        connectedSkills.remove(endpointId);
        alignedPromptSummaries.remove(endpointId);
        registeredFingerprints.remove(endpointId);
        unregisterSkillSubLocked(endpointId);
        registeredToolOwners.remove(endpointId);
        extensions.unregisterToolsByOwner(endpointId);
    }

    public synchronized void clearAll() {
        Set<String> allOwners = new LinkedHashSet<>();
        allOwners.addAll(knownEndpoints.keySet());
        allOwners.addAll(connectedEndpointIds);
        allOwners.addAll(connectedSkills.keySet());
        allOwners.addAll(skillSubscriptions.keySet());
        allOwners.addAll(registeredToolOwners);
        allOwners.addAll(registeredFingerprints.keySet());
        for (String owner : allOwners) {
            unregisterSkillSubLocked(owner);
            extensions.unregisterToolsByOwner(owner);
        }
        connectedEndpointIds.clear();
        connectedSkills.clear();
        alignedPromptSummaries.clear();
        registeredFingerprints.clear();
        registeredToolOwners.clear();
        imageRefRegistry.clear();
        resourceSubscription.cancel();
    }

    private void unregisterSkillSubLocked(@NonNull String ownerId) {
        AgentSubscription previous = skillSubscriptions.remove(ownerId);
        if (previous != null) {
            previous.cancel();
        }
        extensions.unregisterSkillsByOwner(ownerId);
    }

    @NonNull
    private static String toolListFingerprint(@NonNull List<AiToolSpec> tools) {
        if (tools.isEmpty()) {
            return "empty";
        }
        StringBuilder sb = new StringBuilder(tools.size() * 64);
        for (AiToolSpec spec : tools) {
            sb.append(spec.name()).append('|')
                    .append(spec.displayName()).append('|')
                    .append(spec.description()).append('|')
                    .append(spec.parametersJson()).append('|')
                    .append(spec.outputSchemaJson()).append('|')
                    .append(spec.category().name()).append('|')
                    .append(spec.executionClass().name()).append('|')
                    .append(spec.riskTier().name()).append('|')
                    .append(spec.requiresVision()).append('|')
                    .append(spec.retryableOnTransient()).append('|')
                    .append(spec.timeoutMs()).append(';');
        }
        return sb.toString();
    }

    @NonNull
    private String buildConnectedSkillsContext() {
        List<String> onlineSummaries;
        List<String> offlineEntries;
        synchronized (this) {
            onlineSummaries = List.copyOf(alignedPromptSummaries.values());
            offlineEntries = new ArrayList<>();
            for (Map.Entry<String, AgentEndpointPort> entry : knownEndpoints.entrySet()) {
                String ownerId = entry.getKey();
                if (connectedSkills.containsKey(ownerId)
                        || registeredToolOwners.contains(ownerId)
                        || connectedEndpointIds.contains(ownerId)
                        || entry.getValue().isConnected()) {
                    continue;
                }
                offlineEntries.add(formatOfflineEndpointEntry(entry.getValue()));
            }
        }
        StringBuilder sb = new StringBuilder(768);
        sb.append("## Connected Hardware Endpoints (live, authoritative)\n");
        if (onlineSummaries.isEmpty()) {
            sb.append("- None currently connected.\n");
        } else {
            for (String summary : onlineSummaries) {
                sb.append(summary).append('\n');
            }
            sb.append("Invoke the listed tools immediately using their exact tool names when the user asks to see, check battery/status, or adjust settings on these connected devices.\n");
        }
        if (!offlineEntries.isEmpty()) {
            sb.append("\n## Known Disconnected / Offline Hardware Endpoints\n");
            for (String entry : offlineEntries) {
                sb.append(entry).append('\n');
            }
        }
        return sb.toString().trim();
    }

    @NonNull
    private String buildFallbackConnectedSummary(
            @NonNull String ownerId,
            @NonNull AgentEndpointPort endpoint,
            @NonNull List<AiToolSpec> declared) {
        StringBuilder sb = new StringBuilder();
        sb.append("- ").append(resolveEndpointLabel(endpoint)).append(" (`").append(ownerId).append("`): ");
        for (int i = 0; i < declared.size(); i++) {
            if (i > 0) {
                sb.append(", ");
            }
            sb.append(extensions.canonicalToolName(ownerId, declared.get(i).name()));
        }
        return sb.toString();
    }

    @NonNull
    private static String formatOfflineEndpointEntry(@NonNull AgentEndpointPort endpoint) {
        String label = resolveEndpointLabel(endpoint);
        String capabilities = describeOfflineCapabilities(endpoint);
        StringBuilder sb = new StringBuilder(160);
        sb.append("- ").append(label)
                .append(" (`").append(endpoint.endpointId()).append("`)");
        if (!capabilities.isEmpty()) {
            sb.append(" [").append(capabilities).append(']');
        }
        sb.append(": Currently DISCONNECTED — its tools are unavailable. "
                + "Do NOT claim to take photos, check live status, or control this device; "
                + "briefly inform the user that the device is disconnected.");
        return sb.toString();
    }

    @NonNull
    private static String resolveEndpointLabel(@NonNull AgentEndpointPort endpoint) {
        DomainDeviceSkill skill = endpoint.deviceSkill();
        if (skill != null) {
            try {
                DomainDeviceSkill.Snapshot snapshot = skill.describe();
                if (!snapshot.displayName().isBlank()) {
                    return snapshot.displayName().trim();
                }
            } catch (RuntimeException ignored) {
                // Fall back to endpoint kind & id below.
            }
        }
        return switch (endpoint.kind()) {
            case MULTIMODAL_WEARABLE -> "Multimodal Wearable";
            case AUDIO_EARBUDS -> "Audio Earbuds";
            case LOCAL_PHONE -> "Local Phone";
        };
    }

    @NonNull
    private static String describeOfflineCapabilities(@NonNull AgentEndpointPort endpoint) {
        List<String> parts = new ArrayList<>(3);
        if (endpoint.supportsVision()) {
            parts.add("camera/vision");
        }
        if (endpoint.kind() == AgentEndpointPort.EndpointKind.AUDIO_EARBUDS) {
            parts.add("earbuds telemetry & controls");
        } else if (endpoint.kind() == AgentEndpointPort.EndpointKind.MULTIMODAL_WEARABLE) {
            parts.add("wearable telemetry & controls");
        }
        DomainDeviceSkill skill = endpoint.deviceSkill();
        if (skill != null) {
            try {
                String summary = skill.describe().summary().trim();
                if (!summary.isEmpty()) {
                    parts.add(summary);
                }
            } catch (RuntimeException ignored) {
                // Ignore descriptor lookup errors for offline devices.
            }
        }
        return String.join("; ", parts);
    }

    @NonNull
    private String alignToolNamesWithCanonical(
            @NonNull String ownerId,
            @NonNull String sourceText,
            @NonNull List<AiToolSpec> operations) {
        if (sourceText.isEmpty() || operations.isEmpty()) {
            return sourceText;
        }
        String aligned = sourceText;
        for (AiToolSpec op : operations) {
            String rawName = op.name();
            String canonical = extensions.canonicalToolName(ownerId, rawName);
            if (!canonical.equals(rawName)) {
                Pattern tokenPattern = Pattern.compile(
                        "(?<![A-Za-z0-9_])" + Pattern.quote(rawName) + "(?![A-Za-z0-9_])");
                aligned = tokenPattern.matcher(aligned).replaceAll(Matcher.quoteReplacement(canonical));
            }
        }
        return aligned;
    }

    private final class ConnectedDeviceSkillsResource implements ResourceProvider {

        private final List<ResourceDescriptor> descriptors = List.of(new ResourceDescriptor(
                SKILLS_RESOURCE_URI,
                "Hardware Endpoint Topology & Skills",
                "Live authoritative summary of connected embedded hardware skills and known disconnected/offline devices.",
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
    private ToolExecutor toToolExecutor(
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
                requiredCaps,
                spec.displayName(),
                spec.outputSchemaJson(),
                spec.retryableOnTransient());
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
                        callback.accept(new ToolOutcome.Failure(toToolError(result.error(), result.errorCode(), result.errorMessage())));
                        return;
                    }
                    List<AiToolMediaAttachment> media = result.mediaAttachments();
                    List<ContentPart> attachments;
                    if (media.isEmpty()) {
                        attachments = List.of();
                    } else {
                        String fallbackExtractedRefId = null;
                        boolean extractedFallback = false;
                        attachments = new ArrayList<>(media.size());
                        int registeredIndex = 0;
                        for (AiToolMediaAttachment att : media) {
                            if (att.byteLength() <= 0 || !isImageMimeType(att.mimeType())) {
                                continue;
                            }
                            long capturedAtMs = att.capturedAtMs() > 0L
                                    ? att.capturedAtMs()
                                    : System.currentTimeMillis();
                            byte[] bytes = att.bytes();
                            String refId = att.mediaRefId();
                            if (refId == null || refId.isBlank()) {
                                if (!extractedFallback) {
                                    fallbackExtractedRefId = extractImageRefId(result.outputJson());
                                    extractedFallback = true;
                                }
                                refId = resolveAttachmentRefId(fallbackExtractedRefId, registeredIndex);
                            }
                            imageRefRegistry.register(
                                    context.sessionId(), refId, bytes, att.mimeType(), capturedAtMs);
                            registeredIndex++;
                            attachments.add(new ContentPart.Image(
                                    bytes, att.mimeType(), capturedAtMs));
                        }
                    }
                    callback.accept(new ToolOutcome.Respond(
                            result.outputJson(),
                            attachments,
                            result.modelGuidance(),
                            result.displaySummary()));
                });
            }
        };
    }

    private static boolean isImageMimeType(@Nullable String mimeType) {
        return mimeType != null && mimeType.trim().toLowerCase(Locale.ROOT).startsWith("image/");
    }

    @Nullable
    private static String extractImageRefId(@Nullable String outputJson) {
        if (outputJson == null || outputJson.isBlank()) {
            return null;
        }
        try {
            JSONObject obj = new JSONObject(outputJson);
            String refId = obj.optString("image_ref_id", "");
            return refId.isBlank() ? null : refId.trim();
        } catch (JSONException ignored) {
            return null;
        }
    }

    @NonNull
    private String resolveAttachmentRefId(@Nullable String extractedRefId, int index) {
        if (extractedRefId != null && !extractedRefId.isBlank()) {
            return index == 0 ? extractedRefId : extractedRefId + "_" + index;
        }
        return imageRefRegistry.nextGeneratedRefId();
    }

    @NonNull
    private static ToolError toToolError(
            @Nullable AiToolError err,
            @Nullable String fallbackCode,
            @Nullable String fallbackMessage) {
        if (err != null) {
            ToolError.Category category = mapErrorCategory(err.category());
            boolean tripsCircuitBreaker = category == ToolError.Category.TRANSIENT
                    || category == ToolError.Category.INTERNAL;
            return new ToolError(
                    err.code(),
                    category,
                    err.retryable(),
                    tripsCircuitBreaker,
                    err.message(),
                    err.recoveryGuidance(),
                    null);
        }
        String code = (fallbackCode != null && !fallbackCode.isBlank())
                ? fallbackCode : "DEVICE_SKILL_ERR";
        String msg = (fallbackMessage != null && !fallbackMessage.isBlank())
                ? fallbackMessage : "Device skill execution failed";
        return ToolError.fromLegacy(code, msg);
    }

    @NonNull
    private static ToolError.Category mapErrorCategory(@NonNull AiToolError.Category category) {
        return switch (category) {
            case VALIDATION -> ToolError.Category.VALIDATION;
            case PRECONDITION, UNSUPPORTED -> ToolError.Category.PRECONDITION;
            case DEVICE_BUSY -> ToolError.Category.DEVICE_BUSY;
            case DISCONNECTED -> ToolError.Category.DISCONNECTED;
            case TRANSIENT -> ToolError.Category.TRANSIENT;
            case INTERNAL -> ToolError.Category.INTERNAL;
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
