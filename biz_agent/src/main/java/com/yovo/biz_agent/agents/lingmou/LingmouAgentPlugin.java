package com.yovo.biz_agent.agents.lingmou;

import androidx.annotation.NonNull;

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
import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.spi.AgentSpec;
import com.yovo.biz_agent.spi.RealtimeBehaviorHook;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * SDK 内置旗舰多模态个人伴侣 Agent ——「灵眸 (Lingmou)」。
 * <p>作为 `:biz_agent` 多 Agent 平台的内置核心 Agent 之一，默认以「灵眸」身份运行；
 * 宿主应用可通过 {@code HostPersonaOverride} 将对外展示名覆写为自有品牌（如 GGEC Bot）。</p>
 */
public final class LingmouAgentPlugin implements AgentPlugin {

    public static final String AGENT_ID = "agent.lingmou";
    public static final String SDK_BRAND_NAME = "灵眸";
    public static final String CAPABILITY_AMBIENT_COMPANION = "ambient_companion";
    public static final String CAPABILITY_MULTIMODAL_LINGMOU = "lingmou_companion";
    public static final String CAPABILITY_VOICE_DIALOG = "voice_dialog";

    private final AgentSpec spec;
    private final RealtimeBehaviorHook behaviorHook = new LingmouBehaviorHook();

    public LingmouAgentPlugin() {
        AgentDescriptor descriptor = new AgentDescriptor(
                AGENT_ID,
                SDK_BRAND_NAME,
                "Lingmou unified multimodal personal agent supporting interactive voice calls, explicit single-turn Q&A, and unobtrusive ambient companion listening on one realtime channel.",
                AgentArchetype.REALTIME_STREAM,
                ExecutionChannel.AUDIO_REALTIME,
                80,
                Set.of(Modality.AUDIO, Modality.IMAGE, Modality.TEXT),
                Set.of(Modality.AUDIO, Modality.TEXT),
                Set.of(CAPABILITY_AMBIENT_COMPANION, CAPABILITY_MULTIMODAL_LINGMOU, CAPABILITY_VOICE_DIALOG));

        ModelRequirement primaryReq = new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_REALTIME,
                Set.of(ModelCapability.AUDIO_BIDI),
                Set.of(
                        ModelCapability.VISION_IMAGE,
                        ModelCapability.TOOL_CALLING,
                        ModelCapability.SEMANTIC_VAD,
                        ModelCapability.PER_TURN_INSTRUCTION_OVERRIDE),
                ModelTier.REALTIME_OMNI,
                0);

        this.spec = new AgentSpec(
                descriptor,
                new LingmouPromptPolicy(),
                Map.of(ModelRole.PRIMARY, primaryReq),
                ToolPolicy.ALLOW_ALL_STANDARD,
                List.of(new LingmouStaySilentTool()),
                List.of(),
                MemoryPolicy.DEFAULT_CONVERSATIONAL,
                List.of("guardrail.global_enable", "guardrail.network_online", "guardrail.secret_redactor"),
                WakeupPolicy.PROACTIVE_FULL);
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
