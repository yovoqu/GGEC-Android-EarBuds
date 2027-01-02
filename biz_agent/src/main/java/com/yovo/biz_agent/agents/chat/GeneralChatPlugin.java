package com.yovo.biz_agent.agents.chat;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.spi.AgentCapabilities;
import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.spi.AgentSpec;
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

/** 独立特性插件：通用多模态文本对话 Agent（全量取代旧 AiChatSession，零引用其他 Agent）。 */
public final class GeneralChatPlugin implements AgentPlugin {

    public static final String AGENT_ID = "agent.chat.general";
    public static final String CAPABILITY_TEXT_CHAT = AgentCapabilities.TEXT_CHAT;

    private final AgentSpec spec;

    public GeneralChatPlugin() {
        AgentDescriptor descriptor = new AgentDescriptor(
                AGENT_ID,
                "General Chat",
                "Multi-turn streaming text and multimodal assistant with reasoning and tool support.",
                AgentArchetype.TURN_BASED,
                ExecutionChannel.TEXT_CONCURRENT,
                50,
                Set.of(Modality.TEXT, Modality.IMAGE),
                Set.of(Modality.TEXT),
                Set.of(CAPABILITY_TEXT_CHAT));

        ModelRequirement primaryReq = new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_CHAT,
                Set.of(ModelCapability.TEXT_STREAM),
                Set.of(ModelCapability.REASONING, ModelCapability.TOOL_CALLING, ModelCapability.VISION_IMAGE),
                ModelTier.BALANCED,
                0);

        this.spec = new AgentSpec(
                descriptor,
                new GeneralChatPromptPolicy(),
                Map.of(ModelRole.PRIMARY, primaryReq),
                ToolPolicy.CONVERSATIONAL_STANDARD,
                List.of(),
                List.of(),
                MemoryPolicy.DEFAULT_CONVERSATIONAL,
                List.of("guardrail.network_online", "guardrail.secret_redactor"));
    }

    @NonNull
    @Override
    public AgentSpec spec() {
        return spec;
    }
}
