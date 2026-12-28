package com.yovo.biz_agent.spi;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.agent.AgentDescriptor;
import com.yovo.biz_agent.model.memory.MemoryPolicy;
import com.yovo.biz_agent.model.model.ModelRequirement;
import com.yovo.biz_agent.model.model.ModelRole;
import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.model.wakeup.WakeupPolicy;

import java.util.List;
import java.util.Map;
import java.util.Objects;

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
}
