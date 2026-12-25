package com.yovo.biz_agent.agents.voice;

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

/** 独立特性插件：标准交互式语音通话 Agent（高优先级 P100，零引用其他 Agent）。 */
public final class VoiceDialogPlugin implements AgentPlugin {

    public static final String AGENT_ID = "agent.voice.dialog";
    public static final String CAPABILITY_INTERACTIVE_VOICE = "interactive_voice";

    private final AgentSpec spec;
    private final RealtimeBehaviorHook behaviorHook = new VoiceDialogBehaviorHook();

    public VoiceDialogPlugin() {
        AgentDescriptor descriptor = new AgentDescriptor(
                AGENT_ID,
                "Voice Assistant",
                "Interactive full-duplex and push-to-talk live voice assistant.",
                AgentArchetype.REALTIME_STREAM,
                ExecutionChannel.AUDIO_REALTIME,
                100,
                Set.of(Modality.AUDIO, Modality.TEXT, Modality.IMAGE),
                Set.of(Modality.AUDIO, Modality.TEXT),
                Set.of(CAPABILITY_INTERACTIVE_VOICE));

        ModelRequirement primaryReq = new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_REALTIME,
                Set.of(ModelCapability.AUDIO_BIDI),
                Set.of(ModelCapability.TOOL_CALLING, ModelCapability.VISION_IMAGE),
                ModelTier.REALTIME_OMNI,
                0);

        this.spec = new AgentSpec(
                descriptor,
                new VoiceDialogPromptPolicy(),
                Map.of(ModelRole.PRIMARY, primaryReq),
                ToolPolicy.ALLOW_ALL_STANDARD,
                List.of(),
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
