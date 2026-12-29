package com.yovo.biz_agent.spi;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.agent.AgentDescriptor;
import com.yovo.biz_agent.model.memory.MemoryPolicy;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelRequirement;
import com.yovo.biz_agent.model.model.ModelRole;
import com.yovo.biz_agent.model.model.ModelTier;
import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.model.wakeup.WakeupPolicy;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 声明式 Agent 规格（零具体模型 ID、零对端 Agent ID、私有工具隔离）。
 */
public record AgentSpec(
        @NonNull AgentDescriptor descriptor,
        @NonNull InstructionProvider instructions,
        @NonNull Map<ModelRole, ModelRequirement> modelSlots,
        @NonNull ToolPolicy toolPolicy,
        @NonNull List<ToolExecutor> privateTools,
        @NonNull List<String> resourceUris,
        @NonNull MemoryPolicy memoryPolicy,
        @NonNull List<String> guardrailIds,
        @NonNull WakeupPolicy defaultWakeupPolicy) {

    public AgentSpec(
            @NonNull AgentDescriptor descriptor,
            @NonNull InstructionProvider instructions,
            @NonNull Map<ModelRole, ModelRequirement> modelSlots,
            @NonNull ToolPolicy toolPolicy,
            @NonNull List<ToolExecutor> privateTools,
            @NonNull List<String> resourceUris,
            @NonNull MemoryPolicy memoryPolicy,
            @NonNull List<String> guardrailIds) {
        this(descriptor, instructions, modelSlots, toolPolicy, privateTools, resourceUris,
                memoryPolicy, guardrailIds, WakeupPolicy.EXPLICIT_ONLY);
    }

    public AgentSpec {
        Objects.requireNonNull(descriptor, "descriptor");
        Objects.requireNonNull(instructions, "instructions");
        modelSlots = Map.copyOf(Objects.requireNonNull(modelSlots, "modelSlots"));
        Objects.requireNonNull(toolPolicy, "toolPolicy");
        privateTools = List.copyOf(Objects.requireNonNull(privateTools, "privateTools"));
        resourceUris = List.copyOf(Objects.requireNonNull(resourceUris, "resourceUris"));
        Objects.requireNonNull(memoryPolicy, "memoryPolicy");
        guardrailIds = List.copyOf(Objects.requireNonNull(guardrailIds, "guardrailIds"));
        Objects.requireNonNull(defaultWakeupPolicy, "defaultWakeupPolicy");
        if (!modelSlots.containsKey(ModelRole.PRIMARY)) {
            throw new IllegalArgumentException("AgentSpec must declare ModelRole.PRIMARY requirement");
        }
    }

    @NonNull
    public ModelRequirement primaryModelRequirement() {
        return Objects.requireNonNull(modelSlots.get(ModelRole.PRIMARY));
    }

    @androidx.annotation.Nullable
    public ModelRequirement reasonerModelRequirement() {
        return modelSlots.get(ModelRole.REASONER);
    }

    /**
     * 解析面向 HTTP 文本/多模态推理循环（{@code ReasoningLoop}）的模型需求：
     * 若 {@code PRIMARY} 属于实时语音双工槽位（仅要求 {@code AUDIO_BIDI} 而不要求 {@code TEXT_STREAM}，
     * 如统一 PA 插件 {@code YoBotAgentPlugin}），则自动路由至 {@code REASONER} / {@code UTILITY_FAST}
     * 或默认 {@code DEFAULT_CHAT} 文本槽位，绝不把 WebSocket 专属实时语音模型送往 HTTP 文本端点。
     */
    @NonNull
    public ModelRequirement textChannelModelRequirement() {
        ModelRequirement primary = primaryModelRequirement();
        if (primary.requiredCapabilities().contains(ModelCapability.TEXT_STREAM)
                || !primary.requiredCapabilities().contains(ModelCapability.AUDIO_BIDI)) {
            return primary;
        }
        ModelRequirement reasoner = modelSlots.get(ModelRole.REASONER);
        if (reasoner != null && reasoner.requiredCapabilities().contains(ModelCapability.TEXT_STREAM)) {
            return reasoner;
        }
        ModelRequirement utility = modelSlots.get(ModelRole.UTILITY_FAST);
        if (utility != null && utility.requiredCapabilities().contains(ModelCapability.TEXT_STREAM)) {
            return utility;
        }
        return new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_CHAT,
                Set.of(ModelCapability.TEXT_STREAM),
                Set.of(ModelCapability.TOOL_CALLING),
                ModelTier.BALANCED,
                0);
    }
}
