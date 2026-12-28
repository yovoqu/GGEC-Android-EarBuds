package com.yovo.biz_agent.agents.memory_curator;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.agent.AgentArchetype;
import com.yovo.biz_agent.model.agent.AgentDescriptor;
import com.yovo.biz_agent.model.agent.Modality;
import com.yovo.biz_agent.model.memory.MemoryCategory;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.memory.MemoryFact;
import com.yovo.biz_agent.model.memory.MemoryPolicy;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelRequirement;
import com.yovo.biz_agent.model.model.ModelRole;
import com.yovo.biz_agent.model.model.ModelTier;
import com.yovo.biz_agent.model.session.ExecutionChannel;
import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.spi.AgentPlugin;
import com.yovo.biz_agent.spi.AgentSpec;
import com.yovo.biz_agent.spi.WorkflowGraph;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 独立特性插件：Sleep-Time 记忆巩固与双时态事实治理 Workflow Agent（零引用 {@code internal.*} 与其他 Agent）。
 * <p>支持两种运行模式：</p>
 * <ol>
 *   <li>注入 {@link ConsolidationDelegate} 时，直接桥接平台底层 {@code SleepTimeConsolidator} 6 态引擎；</li>
 *   <li>默认无参构造时，执行 4 阶段确定性 Sleep-Time 管线：
 *       {@code extract_episodes -> resolve_facts -> sync_core_blocks -> compact_vault}，
 *       将双时态候选事实（含 {@link MemoryCategory#PROCEDURAL} 程序性习惯）经 {@code WorkflowContext#upsertMemoryFact}
 *       提交至底层双时态冲突消解与异步向量化管线。</li>
 * </ol>
 */
public final class MemoryCuratorPlugin implements AgentPlugin {

    public static final String AGENT_ID = "agent.memory.curator";
    public static final String CAPABILITY_MEMORY_CONSOLIDATION = "memory_consolidation";

    private static final String NODE_EXTRACT = "extract_episodes";
    private static final String NODE_RESOLVE = "resolve_facts";
    private static final String NODE_CORE_SYNC = "sync_core_blocks";
    private static final String NODE_COMPACT = "compact_vault";
    private static final String CORE_KEY_USER = "USER";
    private static final String CORE_KEY_ACTIVE_CONTEXT = "ACTIVE_CONTEXT";

    /**
     * 可选外部巩固委托（允许运行时将 {@code SleepTimeConsolidator} 注入本插件，同时严守 SPI/agents 边界不依赖 internal）。
     */
    @FunctionalInterface
    public interface ConsolidationDelegate {
        @NonNull
        ConsolidationOutcome consolidate(@NonNull WorkflowGraph.WorkflowContext context);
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
    private final WorkflowGraph graph;

    public MemoryCuratorPlugin() {
        this(null);
    }

    public MemoryCuratorPlugin(@Nullable ConsolidationDelegate consolidationDelegate) {
        AgentDescriptor descriptor = new AgentDescriptor(
                AGENT_ID,
                "Memory Curator",
                "Sleep-Time background workflow agent that extracts bi-temporal semantic facts and procedural rules, resolves conflicts, syncs core memory blocks, and compacts vaults.",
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

        Map<String, WorkflowGraph.Node> nodes = new LinkedHashMap<>();
        if (consolidationDelegate != null) {
            nodes.put(NODE_EXTRACT, new DelegatedConsolidationNode(consolidationDelegate));
        } else {
            nodes.put(NODE_EXTRACT, new ExtractEpisodesNode());
            nodes.put(NODE_RESOLVE, new ResolveFactsNode());
            nodes.put(NODE_CORE_SYNC, new SyncCoreBlocksNode());
            nodes.put(NODE_COMPACT, new CompactVaultNode());
        }

        this.graph = new WorkflowGraph() {
            @NonNull
            @Override
            public String startNodeId() {
                return NODE_EXTRACT;
            }

            @NonNull
            @Override
            public Node findNode(@NonNull String nodeId) {
                Node node = nodes.get(nodeId);
                if (node == null) {
                    throw new IllegalArgumentException("Unknown MemoryCurator node: " + nodeId);
                }
                return node;
            }
        };
    }

    @NonNull
    @Override
    public AgentSpec spec() {
        return spec;
    }

    @NonNull
    @Override
    public WorkflowGraph workflowGraph() {
        return graph;
    }

    private static final class DelegatedConsolidationNode implements WorkflowGraph.Node {
        private final ConsolidationDelegate delegate;

        DelegatedConsolidationNode(@NonNull ConsolidationDelegate delegate) {
            this.delegate = delegate;
        }

        @NonNull
        @Override
        public String id() {
            return NODE_EXTRACT;
        }

        @NonNull
        @Override
        public WorkflowGraph.StepResult execute(
                @NonNull Map<String, Object> state,
                @NonNull WorkflowGraph.WorkflowContext context) {
            if (!context.memory().isEnabled()) {
                return new WorkflowGraph.StepResult.Complete(Map.of(
                        "skipped", true, "reason", "memory_disabled"));
            }
            ConsolidationOutcome outcome = delegate.consolidate(context);
            context.logInfo("Sleep-Time delegated consolidation status=" + outcome.status()
                    + " episodes=" + outcome.episodesScanned()
                    + " facts=" + outcome.factsConsolidated());
            return new WorkflowGraph.StepResult.Complete(Map.of(
                    "episodesScanned", outcome.episodesScanned(),
                    "factsConsolidated", outcome.factsConsolidated(),
                    "proceduralRulesConsolidated", outcome.proceduralRulesConsolidated(),
                    "coreBlocksUpdated", outcome.coreBlocksUpdated(),
                    "compacted", outcome.compacted(),
                    "status", outcome.status()));
        }
    }

    private static final class ExtractEpisodesNode implements WorkflowGraph.Node {
        @NonNull
        @Override
        public String id() {
            return NODE_EXTRACT;
        }

        @NonNull
        @Override
        public WorkflowGraph.StepResult execute(
                @NonNull Map<String, Object> state,
                @NonNull WorkflowGraph.WorkflowContext context) {
            if (!context.memory().isEnabled()) {
                return new WorkflowGraph.StepResult.Complete(Map.of(
                        "skipped", true, "reason", "memory_disabled"));
            }
            List<MemoryEpisode> episodes = context.recentEpisodes(50);
            CuratorRuleExtractor.ExtractedBatch batch = CuratorRuleExtractor.extract(episodes, context.nowMs());
            context.logInfo("Extracted " + batch.candidates().size()
                    + " bi-temporal candidates from " + episodes.size() + " episodes");
            return new WorkflowGraph.StepResult.Next(NODE_RESOLVE, Map.of(
                    "episodesScanned", episodes.size(),
                    "candidateFacts", batch.candidates(),
                    "userCoreAdditions", batch.userCoreAdditions(),
                    "activeContextAdditions", batch.activeContextAdditions()));
        }
    }

    private static final class ResolveFactsNode implements WorkflowGraph.Node {
        @NonNull
        @Override
        public String id() {
            return NODE_RESOLVE;
        }

        @NonNull
        @Override
        public WorkflowGraph.StepResult execute(
                @NonNull Map<String, Object> state,
                @NonNull WorkflowGraph.WorkflowContext context) {
            Object raw = state.get("candidateFacts");
            int written = 0;
            int proceduralCount = 0;
            if (raw instanceof List<?> list) {
                for (Object item : list) {
                    if (item instanceof MemoryFact candidate) {
                        context.upsertMemoryFact(candidate);
                        written++;
                        if (candidate.category() == MemoryCategory.PROCEDURAL) {
                            proceduralCount++;
                        }
                    }
                }
            }
            context.logInfo("Resolved and committed " + written + " semantic/procedural facts");
            return new WorkflowGraph.StepResult.Next(NODE_CORE_SYNC, Map.of(
                    "factsConsolidated", written,
                    "proceduralRulesConsolidated", proceduralCount));
        }
    }

    private static final class SyncCoreBlocksNode implements WorkflowGraph.Node {
        @NonNull
        @Override
        public String id() {
            return NODE_CORE_SYNC;
        }

        @NonNull
        @Override
        public WorkflowGraph.StepResult execute(
                @NonNull Map<String, Object> state,
                @NonNull WorkflowGraph.WorkflowContext context) {
            int synced = 0;
            synced += appendLines(state.get("userCoreAdditions"), CORE_KEY_USER, context);
            synced += appendLines(state.get("activeContextAdditions"), CORE_KEY_ACTIVE_CONTEXT, context);
            return new WorkflowGraph.StepResult.Next(NODE_COMPACT, Map.of("coreBlocksSynced", synced));
        }

        private static int appendLines(
                @Nullable Object raw,
                @NonNull String blockKey,
                @NonNull WorkflowGraph.WorkflowContext context) {
            if (!(raw instanceof List<?> list) || list.isEmpty()) {
                return 0;
            }
            int count = 0;
            for (Object item : list) {
                if (item instanceof String line && !line.isBlank()) {
                    context.memory().appendCoreBlock(blockKey, line);
                    count++;
                }
            }
            return count;
        }
    }

    private static final class CompactVaultNode implements WorkflowGraph.Node {
        @NonNull
        @Override
        public String id() {
            return NODE_COMPACT;
        }

        @NonNull
        @Override
        public WorkflowGraph.StepResult execute(
                @NonNull Map<String, Object> state,
                @NonNull WorkflowGraph.WorkflowContext context) {
            context.memory().compact();
            return new WorkflowGraph.StepResult.Complete(Map.of(
                    "episodesScanned", state.getOrDefault("episodesScanned", 0),
                    "factsConsolidated", state.getOrDefault("factsConsolidated", 0),
                    "proceduralRulesConsolidated", state.getOrDefault("proceduralRulesConsolidated", 0),
                    "coreBlocksSynced", state.getOrDefault("coreBlocksSynced", 0),
                    "compacted", true));
        }
    }
}
