package com.yovo.biz_agent.agents.yobot;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.api.EndpointContracts;
import com.yovo.biz_agent.model.agent.AgentArchetype;
import com.yovo.biz_agent.model.agent.AgentDescriptor;
import com.yovo.biz_agent.model.agent.Modality;
import com.yovo.biz_agent.model.memory.MemoryPolicy;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelRequirement;
import com.yovo.biz_agent.model.model.ModelRole;
import com.yovo.biz_agent.model.model.ModelTier;
import com.yovo.biz_agent.model.session.ExecutionChannel;
import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.model.wakeup.WakeupPolicy;
import com.yovo.biz_agent.spi.AgentCapabilities;
import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.spi.AgentSpec;
import com.yovo.biz_agent.spi.RealtimeBehaviorHook;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * YoAgent 平台内置旗舰个人智能体插件之一 ——「YoBot Personal Agent」。
 *
 * <p>严格定位与边界：
 * <ul>
 *   <li>作为运行在 YoAgent 基座之上的独立插件（与 {@code GeneralChatPlugin}、{@code MemoryCuratorPlugin} 平级），
 *       仅依赖基座公开 {@code api/spi/model} 契约，零硬件耦合、零视觉硬耦合；</li>
 *   <li>支持三态实时流（主动陪伴 / 直接对话 / 单轮问答）+ 大小脑协同（{@link ModelRole#PRIMARY} Talker +
 *       {@link ModelRole#REASONER} Reasoner + {@link ModelRole#UTILITY_FAST} Utility）；</li>
 *   <li>对外品牌可通过宿主 {@code HostPersonaOverride} 无痛覆写。</li>
 * </ul>
 * </p>
 */
public final class YoBotAgentPlugin implements AgentPlugin {

    public static final String AGENT_ID = "agent.yobot";
    public static final String SDK_BRAND_NAME = "YoBot";
    public static final String CAPABILITY_PERSONAL_AGENT = AgentCapabilities.PERSONAL_AGENT;
    public static final String CAPABILITY_TEXT_CHAT = AgentCapabilities.TEXT_CHAT;
    public static final String CAPABILITY_AMBIENT_COMPANION = AgentCapabilities.AMBIENT_COMPANION;
    public static final String CAPABILITY_VOICE_DIALOG = AgentCapabilities.VOICE_DIALOG;
    public static final String CAPABILITY_BACKGROUND_PROACTIVE = AgentCapabilities.BACKGROUND_PROACTIVE;
    public static final String CAPABILITY_DEEP_REASONING = AgentCapabilities.DEEP_REASONING;

    /** 统一单 PA 支持的全通道能力矩阵。 */
    public static final Set<String> SUPPORTED_CHANNELS = Set.of(
            "TEXT_CONCURRENT",
            "AUDIO_REALTIME",
            "AMBIENT_COMPANION",
            "BACKGROUND_PROACTIVE");

    private final AgentSpec spec;
    private final RealtimeBehaviorHook behaviorHook = new YoBotRealtimeBehaviorHook();

    public YoBotAgentPlugin() {
        AgentDescriptor descriptor = new AgentDescriptor(
                AGENT_ID,
                SDK_BRAND_NAME,
                "YoBot unified Personal Agent spanning concurrent text chat, interactive voice dialog, unobtrusive ambient companionship, background proactivity, and dual-brain reasoning.",
                AgentArchetype.REALTIME_STREAM,
                ExecutionChannel.AUDIO_REALTIME,
                80,
                Set.of(Modality.AUDIO, Modality.IMAGE, Modality.TEXT),
                Set.of(Modality.AUDIO, Modality.TEXT, Modality.STRUCTURED),
                Set.of(
                        CAPABILITY_PERSONAL_AGENT,
                        CAPABILITY_TEXT_CHAT,
                        CAPABILITY_AMBIENT_COMPANION,
                        CAPABILITY_VOICE_DIALOG,
                        CAPABILITY_BACKGROUND_PROACTIVE,
                        CAPABILITY_DEEP_REASONING));

        ModelRequirement primaryRealtimeReq = new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_REALTIME,
                Set.of(ModelCapability.AUDIO_BIDI),
                Set.of(
                        ModelCapability.VISION_IMAGE,
                        ModelCapability.TOOL_CALLING,
                        ModelCapability.SEMANTIC_VAD,
                        ModelCapability.PER_TURN_INSTRUCTION_OVERRIDE),
                ModelTier.REALTIME_OMNI,
                0);

        ModelRequirement reasonerReq = new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_CHAT,
                Set.of(ModelCapability.TEXT_STREAM),
                Set.of(
                        ModelCapability.REASONING,
                        ModelCapability.TOOL_CALLING,
                        ModelCapability.VISION_IMAGE),
                ModelTier.REASONING,
                0);

        ModelRequirement utilityReq = new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_FAST_UTILITY,
                Set.of(ModelCapability.TEXT_STREAM),
                Set.of(ModelCapability.JSON_SCHEMA),
                ModelTier.FAST,
                0);

        ModelRequirement extractionReq = new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_FAST_UTILITY,
                Set.of(ModelCapability.TEXT_STREAM),
                Set.of(ModelCapability.JSON_SCHEMA),
                ModelTier.FAST,
                0);

        ModelRequirement embeddingReq = new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_EMBEDDING,
                Set.of(ModelCapability.EMBEDDING),
                Set.of(),
                ModelTier.FAST,
                0);

        this.spec = new AgentSpec(
                descriptor,
                new YoBotPromptPolicy(),
                Map.of(
                        ModelRole.PRIMARY, primaryRealtimeReq,
                        ModelRole.REASONER, reasonerReq,
                        ModelRole.UTILITY_FAST, utilityReq,
                        ModelRole.EXTRACTION, extractionReq,
                        ModelRole.EMBEDDING, embeddingReq),
                ToolPolicy.PERSONAL_AGENT_FULL,
                List.of(new YoBotStaySilentTool(), new YoBotEscalateReasonerTool()),
                List.of(EndpointContracts.SKILLS_RESOURCE_URI),
                MemoryPolicy.DEFAULT_CONVERSATIONAL,
                List.of("guardrail.global_enable", "guardrail.network_online", "guardrail.secret_redactor"),
                WakeupPolicy.PROACTIVE_FULL);
    }

    @NonNull
    public Set<String> supportedChannels() {
        return SUPPORTED_CHANNELS;
    }

    @NonNull
    @Override
    public AgentSpec spec() {
        return spec;
    }

    @NonNull
    @Override
    public RealtimeBehaviorHook realtimeBehavior() {
        return behaviorHook;
    }
}
