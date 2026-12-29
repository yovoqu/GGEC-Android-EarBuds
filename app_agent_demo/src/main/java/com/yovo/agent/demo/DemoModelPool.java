package com.yovo.agent.demo;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.ModelPoolPort;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelDescriptor;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ModelTier;
import com.yovo.biz_agent.model.model.ModelTransportKind;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.lib_ai.api.YoProtocol;
import com.yovo.lib_ai.realtime.YoRealtimeCapabilities;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 独立测试 Demo 的 ModelPoolPort 实现：
 * <ul>
 *   <li>严格区分 ChatGPT Realtime ({@code gpt-realtime*})、ChatGPT Live ({@code gpt-live*}) 与 Qwen Omni Realtime；</li>
 *   <li>根据 L0 {@link YoRealtimeCapabilities} 如实映射每个语音模型的能力集合，绝不虚报 Live 模型支持直投图像或回合内工具；</li>
 *   <li>根据当前选中的 {@link DemoConfigStore.ProviderPreset} 动态提供全局默认槽位。</li>
 * </ul>
 */
public final class DemoModelPool implements ModelPoolPort {

    public static final String PROVIDER_OPENAI = "openai";
    public static final String PROVIDER_QWEN = "qwen";
    public static final String PROVIDER_LOCAL_LOOPBACK = "demo_local";
    public static final String LOCAL_LOOPBACK_MODEL_ID = "demo-local-chat";
    public static final ModelRef LOCAL_LOOPBACK_REF =
            new ModelRef(PROVIDER_LOCAL_LOOPBACK, LOCAL_LOOPBACK_MODEL_ID);

    private final DemoConfigStore configStore;
    private final Map<String, ModelRef> agentBindings = new ConcurrentHashMap<>();
    @Nullable
    private volatile String localLoopbackBaseUrl;

    public DemoModelPool(@NonNull DemoConfigStore configStore) {
        this.configStore = Objects.requireNonNull(configStore, "configStore");
    }

    /** 绑定或清除嵌入式环回本地模型端点（仅用于实机离线确定性 E2E 自检）。 */
    public void setLocalLoopbackBaseUrl(@Nullable String baseUrl) {
        this.localLoopbackBaseUrl = (baseUrl == null || baseUrl.isBlank()) ? null : baseUrl.trim();
    }

    @NonNull
    public ModelRef activeRealtimeRef() {
        DemoConfigStore.Config cfg = configStore.load();
        return switch (cfg.preset()) {
            case CHATGPT_REALTIME -> new ModelRef(PROVIDER_OPENAI, cfg.openaiRealtimeModel());
            case CHATGPT_LIVE -> new ModelRef(PROVIDER_OPENAI, cfg.openaiLiveModel());
            case QWEN_REALTIME -> new ModelRef(PROVIDER_QWEN, cfg.qwenRealtimeModel());
        };
    }

    @NonNull
    public ModelRef activeChatRef() {
        DemoConfigStore.Config cfg = configStore.load();
        return switch (cfg.preset()) {
            case CHATGPT_REALTIME, CHATGPT_LIVE -> new ModelRef(PROVIDER_OPENAI, cfg.openaiChatModel());
            case QWEN_REALTIME -> new ModelRef(PROVIDER_QWEN, cfg.qwenChatModel());
        };
    }

    @NonNull
    public ModelRef activeReasonerRef() {
        DemoConfigStore.Config cfg = configStore.load();
        return switch (cfg.preset()) {
            case CHATGPT_REALTIME, CHATGPT_LIVE -> new ModelRef(PROVIDER_OPENAI, cfg.openaiReasonerModel());
            case QWEN_REALTIME -> new ModelRef(PROVIDER_QWEN, cfg.qwenReasonerModel());
        };
    }

    @NonNull
    @Override
    public List<ModelDescriptor> listModels() {
        DemoConfigStore.Config cfg = configStore.load();
        List<ModelDescriptor> list = new ArrayList<>();

        list.add(buildVoiceDescriptor(
                PROVIDER_OPENAI,
                cfg.openaiRealtimeModel(),
                "ChatGPT Realtime (" + cfg.openaiRealtimeModel() + ")",
                "Turn-based GA /v1/realtime",
                cfg.openaiBaseUrl(),
                cfg.hasOpenAiKey()));

        list.add(buildVoiceDescriptor(
                PROVIDER_OPENAI,
                cfg.openaiLiveModel(),
                "ChatGPT Live (" + cfg.openaiLiveModel() + ")",
                "Native Full-Duplex /v1/live/sessions",
                cfg.openaiBaseUrl(),
                cfg.hasOpenAiKey()));

        list.add(new ModelDescriptor(
                new ModelRef(PROVIDER_OPENAI, cfg.openaiChatModel()),
                "ChatGPT Chat (" + cfg.openaiChatModel() + ")",
                "OpenAI Responses / Chat",
                ModelTransportKind.HTTP_CHAT,
                ModelTier.FAST,
                Set.of(
                        ModelCapability.TEXT_STREAM,
                        ModelCapability.TOOL_CALLING,
                        ModelCapability.VISION_IMAGE,
                        ModelCapability.JSON_SCHEMA),
                128_000,
                16_384,
                cfg.hasOpenAiKey()));

        list.add(new ModelDescriptor(
                new ModelRef(PROVIDER_OPENAI, cfg.openaiReasonerModel()),
                "ChatGPT Reasoner (" + cfg.openaiReasonerModel() + ")",
                "OpenAI System 2 Reasoner",
                ModelTransportKind.HTTP_CHAT,
                ModelTier.REASONING,
                Set.of(
                        ModelCapability.TEXT_STREAM,
                        ModelCapability.REASONING,
                        ModelCapability.TOOL_CALLING,
                        ModelCapability.VISION_IMAGE,
                        ModelCapability.JSON_SCHEMA),
                128_000,
                16_384,
                cfg.hasOpenAiKey()));

        list.add(buildVoiceDescriptor(
                PROVIDER_QWEN,
                cfg.qwenRealtimeModel(),
                "Qwen Omni Realtime (" + cfg.qwenRealtimeModel() + ")",
                "DashScope /api-ws/v1/realtime",
                cfg.qwenRealtimeBaseUrl(),
                cfg.hasQwenKey()));

        list.add(new ModelDescriptor(
                new ModelRef(PROVIDER_QWEN, cfg.qwenChatModel()),
                "Qwen Chat (" + cfg.qwenChatModel() + ")",
                "DashScope Compatible Chat",
                ModelTransportKind.HTTP_CHAT,
                ModelTier.FAST,
                Set.of(
                        ModelCapability.TEXT_STREAM,
                        ModelCapability.TOOL_CALLING,
                        ModelCapability.JSON_SCHEMA),
                128_000,
                8_192,
                cfg.hasQwenKey()));

        list.add(new ModelDescriptor(
                new ModelRef(PROVIDER_QWEN, cfg.qwenReasonerModel()),
                "Qwen Reasoner (" + cfg.qwenReasonerModel() + ")",
                "DashScope System 2 Reasoner",
                ModelTransportKind.HTTP_CHAT,
                ModelTier.REASONING,
                Set.of(
                        ModelCapability.TEXT_STREAM,
                        ModelCapability.REASONING,
                        ModelCapability.TOOL_CALLING,
                        ModelCapability.JSON_SCHEMA),
                128_000,
                8_192,
                cfg.hasQwenKey()));

        String loopbackUrl = localLoopbackBaseUrl;
        if (loopbackUrl != null) {
            list.add(new ModelDescriptor(
                    LOCAL_LOOPBACK_REF,
                    "Demo Local Loopback Chat",
                    "Embedded 127.0.0.1 OpenAI-Compatible Mock",
                    ModelTransportKind.HTTP_CHAT,
                    ModelTier.FAST,
                    Set.of(
                            ModelCapability.TEXT_STREAM,
                            ModelCapability.TOOL_CALLING,
                            ModelCapability.JSON_SCHEMA),
                    32_000,
                    4_096,
                    true));
        }

        return List.copyOf(list);
    }

    @NonNull
    @Override
    public Map<ModelCapabilitySlot, ModelRef> globalDefaults() {
        Map<ModelCapabilitySlot, ModelRef> defaults = new EnumMap<>(ModelCapabilitySlot.class);
        defaults.put(ModelCapabilitySlot.DEFAULT_REALTIME, activeRealtimeRef());
        defaults.put(ModelCapabilitySlot.DEFAULT_CHAT, activeChatRef());
        defaults.put(ModelCapabilitySlot.DEFAULT_REASONER, activeReasonerRef());
        defaults.put(ModelCapabilitySlot.DEFAULT_FAST_UTILITY, activeChatRef());
        return defaults;
    }

    @NonNull
    @Override
    public Map<String, ModelRef> perAgentBindings() {
        return Map.copyOf(agentBindings);
    }

    @Override
    public void setPerAgentBinding(@NonNull String agentId, @Nullable ModelRef ref) {
        if (ref == null) {
            agentBindings.remove(agentId);
        } else {
            agentBindings.put(agentId, ref);
        }
    }

    @Nullable
    @Override
    public ResolvedModelEndpoint resolveEndpoint(@NonNull ModelRef ref) {
        DemoConfigStore.Config cfg = configStore.load();
        ModelDescriptor matched = null;
        for (ModelDescriptor descriptor : listModels()) {
            if (descriptor.ref().equals(ref)) {
                matched = descriptor;
                break;
            }
        }
        if (matched == null) {
            return null;
        }
        if (PROVIDER_OPENAI.equals(ref.providerId())) {
            if (!cfg.hasOpenAiKey()) {
                return null;
            }
            if (matched.transportKind() == ModelTransportKind.WEBSOCKET_REALTIME) {
                return new ResolvedModelEndpoint(
                        matched,
                        stripTrailingV1(cfg.openaiBaseUrl()),
                        cfg.openaiApiKey(),
                        YoProtocol.RESPONSES.id(),
                        cfg.openaiVoice());
            }
            return new ResolvedModelEndpoint(
                    matched,
                    cfg.openaiBaseUrl(),
                    cfg.openaiApiKey(),
                    YoProtocol.CHAT_COMPLETIONS.id(),
                    cfg.openaiVoice());
        }
        if (PROVIDER_QWEN.equals(ref.providerId())) {
            if (!cfg.hasQwenKey()) {
                return null;
            }
            if (matched.transportKind() == ModelTransportKind.WEBSOCKET_REALTIME) {
                return new ResolvedModelEndpoint(
                        matched,
                        cfg.qwenRealtimeBaseUrl(),
                        cfg.qwenApiKey(),
                        YoProtocol.CHAT_COMPLETIONS.id(),
                        cfg.qwenVoice());
            }
            return new ResolvedModelEndpoint(
                    matched,
                    cfg.qwenBaseUrl(),
                    cfg.qwenApiKey(),
                    YoProtocol.CHAT_COMPLETIONS.id(),
                    cfg.qwenVoice());
        }
        if (PROVIDER_LOCAL_LOOPBACK.equals(ref.providerId())) {
            String loopbackUrl = localLoopbackBaseUrl;
            if (loopbackUrl == null) {
                return null;
            }
            return new ResolvedModelEndpoint(
                    matched,
                    loopbackUrl,
                    "sk-demo-local-loopback-key-00000000",
                    YoProtocol.CHAT_COMPLETIONS.id(),
                    "alloy");
        }
        return null;
    }

    @Nullable
    @Override
    public String userCustomInstructions() {
        return "You are YoBot running inside the standalone Agent Test Workbench. Keep answers crisp, structured, and under 2 sentences unless asked for detail.";
    }

    @Override
    public boolean isMemoryEnabled() {
        return true;
    }

    @NonNull
    private static ModelDescriptor buildVoiceDescriptor(
            @NonNull String providerId,
            @NonNull String modelId,
            @NonNull String displayName,
            @NonNull String subtitle,
            @NonNull String baseUrl,
            boolean configured) {
        YoRealtimeCapabilities caps = YoRealtimeCapabilities.resolve(baseUrl, modelId);
        Set<ModelCapability> set = EnumSet.of(ModelCapability.AUDIO_BIDI);
        if (caps.toolCalling()) {
            set.add(ModelCapability.TOOL_CALLING);
        }
        if (caps.visionInput()) {
            set.add(ModelCapability.VISION_IMAGE);
        }
        if (caps.semanticVad()) {
            set.add(ModelCapability.SEMANTIC_VAD);
        }
        if (caps.perTurnInstructions()) {
            set.add(ModelCapability.PER_TURN_INSTRUCTION_OVERRIDE);
        }
        if (caps.nativeFullDuplex()) {
            set.add(ModelCapability.NATIVE_FULL_DUPLEX);
        }
        if (caps.delegationSupported()) {
            set.add(ModelCapability.CLIENT_DELEGATION);
        }
        if (caps.instructionAppendSupported() || caps.commentaryAppendSupported()) {
            set.add(ModelCapability.LIVE_CONTEXT_INJECTION);
        }
        return new ModelDescriptor(
                new ModelRef(providerId, modelId),
                displayName,
                subtitle,
                ModelTransportKind.WEBSOCKET_REALTIME,
                ModelTier.REALTIME_OMNI,
                set,
                128_000,
                4_096,
                configured);
    }

    @NonNull
    private static String stripTrailingV1(@NonNull String url) {
        String trimmed = url.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        if (trimmed.endsWith("/v1")) {
            return trimmed.substring(0, trimmed.length() - 3);
        }
        return trimmed;
    }
}
