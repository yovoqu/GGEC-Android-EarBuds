package com.ggec.iot.provider.biz_agent.node;

import android.os.Looper;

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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 设备节点工具与 {@code SKILL.md} 生命周期桥接适配器：
 * <ul>
 *   <li>严格按 {@link DomainDeviceSkill.Snapshot#contentHash()}（无技能描述的回退节点按工具列表签名）去重，
 *       杜绝 VAD / 环境流高频事件触发重复注册与 {@code session.update} 风暴；</li>
 *   <li>完整追踪所有已注册工具命名空间 {@link #registeredToolOwners}，
 *       保证 {@link #clearAll()} 同步注销缺乏 {@code deviceSkill()} 的回退节点。</li>
 * </ul>
 */
public final class DeviceNodeBridgeAdapter {

    public static final String SKILLS_RESOURCE_URI = "resource://endpoint/skills";

    private final ExtensionApi extensions;
    private final Map<String, DomainDeviceSkill.Snapshot> connectedSkills = new LinkedHashMap<>();
    private final Map<String, String> alignedPromptSummaries = new LinkedHashMap<>();
    private final Map<String, String> registeredFingerprints = new LinkedHashMap<>();
    private final Map<String, AgentSubscription> skillSubscriptions = new LinkedHashMap<>();
    private final Set<String> registeredToolOwners = new LinkedHashSet<>();
    private final AgentSubscription resourceSubscription;
    private final ExecutorService imageCompressionExecutor;

    public DeviceNodeBridgeAdapter(@NonNull ExtensionApi extensions) {
        this.extensions = Objects.requireNonNull(extensions, "extensions");
        this.resourceSubscription = this.extensions.registerResource(new ConnectedDeviceSkillsResource());
        this.imageCompressionExecutor = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "ai-tool-image-compress");
            thread.setDaemon(true);
            return thread;
        });
    }

    public synchronized void syncEndpoint(@NonNull AgentEndpointPort endpoint) {
        Objects.requireNonNull(endpoint, "endpoint");
        String ownerId = endpoint.endpointId();
        if (!endpoint.isConnected()) {
            clearEndpoint(ownerId);
            return;
        }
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

        if (declared.isEmpty()) {
            if (registeredToolOwners.remove(ownerId)) {
                extensions.unregisterToolsByOwner(ownerId);
            }
        } else {
            List<ToolExecutor> executors = new ArrayList<>(declared.size());
            for (AiToolSpec spec : declared) {
                executors.add(toToolExecutor(endpoint, spec));
            }
            extensions.registerTools(ownerId, executors);
            registeredToolOwners.add(ownerId);
        }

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
            skillSubscriptions.put(ownerId, extensions.registerSkill(descriptor, alignedMarkdown));
        } else {
            connectedSkills.remove(ownerId);
            alignedPromptSummaries.remove(ownerId);
        }
        registeredFingerprints.put(ownerId, fingerprint);
    }

    public synchronized void clearEndpoint(@NonNull String endpointId) {
        Objects.requireNonNull(endpointId, "endpointId");
        connectedSkills.remove(endpointId);
        alignedPromptSummaries.remove(endpointId);
        registeredFingerprints.remove(endpointId);
        unregisterSkillSubLocked(endpointId);
        registeredToolOwners.remove(endpointId);
        extensions.unregisterToolsByOwner(endpointId);
    }

    public synchronized void clearAll() {
        Set<String> allOwners = new LinkedHashSet<>();
        allOwners.addAll(connectedSkills.keySet());
        allOwners.addAll(skillSubscriptions.keySet());
        allOwners.addAll(registeredToolOwners);
        allOwners.addAll(registeredFingerprints.keySet());
        for (String owner : allOwners) {
            unregisterSkillSubLocked(owner);
            extensions.unregisterToolsByOwner(owner);
        }
        connectedSkills.clear();
        alignedPromptSummaries.clear();
        registeredFingerprints.clear();
        registeredToolOwners.clear();
        resourceSubscription.cancel();
        imageCompressionExecutor.shutdownNow();
    }

    private void unregisterSkillSubLocked(@NonNull String ownerId) {
        AgentSubscription previous = skillSubscriptions.remove(ownerId);
        if (previous != null) {
            previous.cancel();
        }
    }

    @NonNull
    private static String toolListFingerprint(@NonNull List<AiToolSpec> tools) {
        if (tools.isEmpty()) {
            return "empty";
        }
        StringBuilder sb = new StringBuilder(tools.size() * 64);
        for (AiToolSpec spec : tools) {
            sb.append(spec.name()).append('|')
                    .append(spec.description()).append('|')
                    .append(spec.parametersJson()).append('|')
                    .append(spec.category().name()).append('|')
                    .append(spec.executionClass().name()).append('|')
                    .append(spec.riskTier().name()).append('|')
                    .append(spec.requiresVision()).append('|')
                    .append(spec.timeoutMs()).append(';');
        }
        return sb.toString();
    }

    @NonNull
    private String buildConnectedSkillsContext() {
        List<String> summaries;
        synchronized (this) {
            if (alignedPromptSummaries.isEmpty()) {
                return "Connected Personal Hardware Skills: None currently connected.";
            }
            summaries = List.copyOf(alignedPromptSummaries.values());
        }
        StringBuilder sb = new StringBuilder(512);
        sb.append("Connected Personal Hardware Skills (live, authoritative):\n");
        for (String summary : summaries) {
            sb.append(summary).append('\n');
        }
        sb.append("Invoke the listed tools immediately using their exact tool names when the user asks to see, check battery/status, or adjust settings on these devices.");
        return sb.toString().trim();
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
                    byte[] imgBytes = result.imageBytes();
                    if (!result.hasImage() || imgBytes == null) {
                        callback.accept(new ToolOutcome.Respond(result.outputJson(), List.of()));
                        return;
                    }
                    String mime = result.imageMimeType() != null ? result.imageMimeType() : "image/jpeg";
                    Runnable compressAndRespond = () -> {
                        byte[] compressed = ImageFrameCompressor.compressForRealtime(imgBytes, mime);
                        List<ContentPart> atts = List.of(new ContentPart.Image(
                                compressed, mime, System.currentTimeMillis()));
                        callback.accept(new ToolOutcome.Respond(result.outputJson(), atts));
                    };
                    if (Looper.myLooper() == Looper.getMainLooper() && !imageCompressionExecutor.isShutdown()) {
                        imageCompressionExecutor.execute(compressAndRespond);
                    } else {
                        compressAndRespond.run();
                    }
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
