package com.yovo.biz_agent.agents.companion;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.spi.AgentSpec;
import com.yovo.biz_agent.spi.RealtimeBehaviorHook;
import com.yovo.biz_agent.model.agent.AgentArchetype;
import com.yovo.biz_agent.model.agent.AgentDescriptor;
import com.yovo.biz_agent.model.session.ExecutionChannel;
import com.yovo.biz_agent.model.memory.MemoryPolicy;
import com.yovo.biz_agent.model.agent.Modality;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelRequirement;
import com.yovo.biz_agent.model.model.ModelRole;
import com.yovo.biz_agent.model.model.ModelTier;
import com.yovo.biz_agent.model.tool.ToolPolicy;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** 独立特性插件：主动式陪伴 Agent（零引用其他 Agent，删包零编译影响）。 */
public final class ProactiveCompanionPlugin implements AgentPlugin {

    public static final String AGENT_ID = "agent.companion.proactive";
    public static final String CAPABILITY_AMBIENT_COMPANION = "ambient_companion";

    private final AgentSpec spec;
    private final RealtimeBehaviorHook behaviorHook = new CompanionBehaviorHook();

    public ProactiveCompanionPlugin() {
        AgentDescriptor descriptor = new AgentDescriptor(
                AGENT_ID,
                "Proactive Companion",
                "Continuous multimodal ambient companion that speaks only when helpful and answers explicit turns immediately.",
                AgentArchetype.REALTIME_STREAM,
                ExecutionChannel.AUDIO_REALTIME,
                50,
                Set.of(Modality.AUDIO, Modality.IMAGE, Modality.TEXT),
                Set.of(Modality.AUDIO, Modality.TEXT),
                Set.of(CAPABILITY_AMBIENT_COMPANION));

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
                new CompanionPromptPolicy(),
                Map.of(ModelRole.PRIMARY, primaryReq),
                ToolPolicy.ALLOW_ALL_STANDARD,
                List.of(new StaySilentTool()),
                List.of(),
                MemoryPolicy.DEFAULT_CONVERSATIONAL,
                List.of("guardrail.global_enable", "guardrail.network_online", "guardrail.secret_redactor"));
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
