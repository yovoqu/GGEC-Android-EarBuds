package com.yovo.biz_agent.agents.memory_curator;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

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
import com.yovo.biz_agent.spi.AgentCapabilities;
import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.spi.AgentSpec;
import com.yovo.biz_agent.spi.WorkflowDefinition;
import com.yovo.biz_agent.spi.WorkflowExecutionContext;
import com.yovo.biz_agent.spi.WorkflowNode;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 独立特性插件：Sleep-Time 记忆巩固 Workflow Agent（零重复规则抽取器，统一委托平台 {@code SleepTimeConsolidator}）。
 * <p>基于强类型 {@link WorkflowDefinition} 运行在 {@code SuperstepWorkflowEngine} 上，确保水位线单调推进且无重复扫描。</p>
 */
public final class MemoryCuratorPlugin implements AgentPlugin {

    public static final String AGENT_ID = "agent.memory.curator";
    public static final String WORKFLOW_ID = "workflow.memory.consolidation";
    public static final String CAPABILITY_MEMORY_CONSOLIDATION = AgentCapabilities.MEMORY_CONSOLIDATION;
    private static final String NODE_CONSOLIDATE = "consolidate_sleep_time";

    /** 平台巩固引擎委托契约（严守 SPI/agents 边界不依赖 internal.*）。 */
    @FunctionalInterface
    public interface ConsolidationDelegate {
        @NonNull
        ConsolidationOutcome consolidate(@NonNull WorkflowExecutionContext context);
    }

    /** 巩固执行结果摘要。 */
    public record ConsolidationOutcome(
            int episodesScanned,
            int factsConsolidated,
            int proceduralRulesConsolidated,
            int coreBlocksUpdated,
            boolean compacted,
            @NonNull String status) {

        public ConsolidationOutcome {
            Objects.requireNonNull(status, "status");
        }
    }

    private final AgentSpec spec;
    private final WorkflowDefinition workflowDefinition;

    public MemoryCuratorPlugin() {
        this(null);
    }

    public MemoryCuratorPlugin(@Nullable ConsolidationDelegate consolidationDelegate) {
        AgentDescriptor descriptor = new AgentDescriptor(
                AGENT_ID,
                "Memory Curator",
                "Sleep-Time background workflow agent delegating consolidation, conflict resolution, and core block sync to the platform SleepTimeConsolidator.",
                AgentArchetype.BACKGROUND_WORKFLOW,
                ExecutionChannel.BACKGROUND_WORKFLOW,
                20,
                Set.of(Modality.TEXT),
                Set.of(Modality.STRUCTURED),
                Set.of(CAPABILITY_MEMORY_CONSOLIDATION));

        ModelRequirement extractionReq = new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_FAST_UTILITY,
                Set.of(ModelCapability.TEXT_STREAM),
                Set.of(ModelCapability.JSON_SCHEMA),
                ModelTier.FAST,
                0);

        this.spec = new AgentSpec(
                descriptor,
                caps -> "Extract concise bi-temporal atomic facts, procedural user rules, and core profile updates in JSON.",
                Map.of(ModelRole.PRIMARY, extractionReq),
                ToolPolicy.NONE,
                List.of(),
                List.of(),
                MemoryPolicy.DISABLED,
                List.of());

        WorkflowNode consolidateNode = context -> {
            if (!context.memory().isEnabled()) {
                return WorkflowNode.StatePatch.of(Map.of(
                        "skipped", true,
                        "status", "memory_disabled"));
            }
            if (consolidationDelegate == null) {
                context.memory().triggerSleepConsolidation();
                return WorkflowNode.StatePatch.of(Map.of(
                        "status", "delegated_async",
                        "episodesScanned", 0,
                        "factsConsolidated", 0,
                        "compacted", false));
            }
            ConsolidationOutcome outcome = consolidationDelegate.consolidate(context);
            Map<String, Object> delta = new LinkedHashMap<>();
            delta.put("episodesScanned", outcome.episodesScanned());
            delta.put("factsConsolidated", outcome.factsConsolidated());
            delta.put("proceduralRulesConsolidated", outcome.proceduralRulesConsolidated());
            delta.put("coreBlocksUpdated", outcome.coreBlocksUpdated());
            delta.put("compacted", outcome.compacted());
            delta.put("status", outcome.status());
            context.logInfo("Sleep-Time consolidation completed status=" + outcome.status()
                    + " episodes=" + outcome.episodesScanned()
                    + " facts=" + outcome.factsConsolidated());
            return WorkflowNode.StatePatch.of(delta);
        };

        this.workflowDefinition = WorkflowDefinition.builder(WORKFLOW_ID)
                .addNode(NODE_CONSOLIDATE, consolidateNode)
                .setEntry(NODE_CONSOLIDATE)
                .addEdge(NODE_CONSOLIDATE, WorkflowDefinition.END)
                .build();
    }

    @NonNull
    @Override
    public AgentSpec spec() {
        return spec;
    }

    @NonNull
    @Override
    public WorkflowDefinition workflowDefinition() {
        return workflowDefinition;
    }
}
