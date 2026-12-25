package com.yovo.biz_agent.agents.memory_curator;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.agent.AgentArchetype;
import com.yovo.biz_agent.model.agent.AgentDescriptor;
import com.yovo.biz_agent.model.agent.Modality;
import com.yovo.biz_agent.model.memory.MemoryCategory;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.memory.MemoryFact;
import com.yovo.biz_agent.model.memory.MemoryPolicy;
import com.yovo.biz_agent.model.memory.MemoryScope;
import com.yovo.biz_agent.model.memory.MemoryStatus;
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

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 独立特性插件：后台记忆巩固与压缩 3 阶段确定性 Workflow Agent（零引用其他 Agent）：
 * {@code scan_episodes -> consolidate_facts -> compact_vault}。
 */
public final class MemoryCuratorPlugin implements AgentPlugin {

    public static final String AGENT_ID = "agent.memory.curator";
    public static final String CAPABILITY_MEMORY_CONSOLIDATION = "memory_consolidation";

    private static final String NODE_SCAN = "scan_episodes";
    private static final String NODE_CONSOLIDATE = "consolidate_facts";
    private static final String NODE_COMPACT = "compact_vault";

    private final AgentSpec spec;
    private final WorkflowGraph graph;

    public MemoryCuratorPlugin() {
        AgentDescriptor descriptor = new AgentDescriptor(
                AGENT_ID,
                "Memory Curator",
                "Background workflow agent that extracts durable semantic facts from episodic logs and compacts memory vaults.",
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
                caps -> "Extract concise atomic semantic facts and conflict resolutions in JSON.",
                Map.of(ModelRole.PRIMARY, extractionReq),
                ToolPolicy.NONE,
                List.of(),
                List.of(),
                MemoryPolicy.DISABLED,
                List.of());

        Map<String, WorkflowGraph.Node> nodes = new LinkedHashMap<>();
        nodes.put(NODE_SCAN, new ScanEpisodesNode());
        nodes.put(NODE_CONSOLIDATE, new ConsolidateFactsNode());
        nodes.put(NODE_COMPACT, new CompactVaultNode());

        this.graph = new WorkflowGraph() {
            @NonNull
            @Override
            public String startNodeId() {
                return NODE_SCAN;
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

    private static final class ScanEpisodesNode implements WorkflowGraph.Node {
        @NonNull
        @Override
        public String id() {
            return NODE_SCAN;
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
            List<String> candidates = new ArrayList<>();
            Set<String> seenNormalized = new LinkedHashSet<>();
            for (MemoryEpisode ep : episodes) {
                if (!"user".equalsIgnoreCase(ep.role())) {
                    continue;
                }
                String text = ep.content().trim();
                if (isDurableCandidate(text)) {
                    String norm = text.toLowerCase(Locale.ROOT);
                    if (seenNormalized.add(norm)) {
                        candidates.add(text);
                    }
                }
            }
            context.logInfo("Scanned " + episodes.size() + " episodes, found " + candidates.size() + " candidates");
            return new WorkflowGraph.StepResult.Next(NODE_CONSOLIDATE, Map.of(
                    "episodesScanned", episodes.size(),
                    "candidateFacts", List.copyOf(candidates)));
        }

        private static boolean isDurableCandidate(@NonNull String text) {
            if (text.length() < 6 || text.length() > 240) {
                return false;
            }
            String lower = text.toLowerCase(Locale.ROOT);
            return lower.contains("我喜欢") || lower.contains("我不喜欢") || lower.contains("记住")
                    || lower.contains("我是") || lower.contains("习惯")
                    || lower.contains("i prefer") || lower.contains("remember that")
                    || lower.contains("my name is") || lower.contains("i usually");
        }
    }

    private static final class ConsolidateFactsNode implements WorkflowGraph.Node {
        @NonNull
        @Override
        public String id() {
            return NODE_CONSOLIDATE;
        }

        @NonNull
        @Override
        @SuppressWarnings("unchecked")
        public WorkflowGraph.StepResult execute(
                @NonNull Map<String, Object> state,
                @NonNull WorkflowGraph.WorkflowContext context) {
            Object raw = state.get("candidateFacts");
            int written = 0;
            if (raw instanceof List<?> list) {
                long now = context.nowMs();
                for (Object item : list) {
                    if (!(item instanceof String content) || content.isBlank()) {
                        continue;
                    }
                    String clean = content.trim();
                    String title = clean.length() > 32 ? clean.substring(0, 32) : clean;
                    MemoryFact fact = new MemoryFact(
                            "fact_cur_" + UUID.randomUUID().toString().replace("-", "").substring(0, 10),
                            MemoryScope.GLOBAL,
                            MemoryCategory.PREFERENCE,
                            title,
                            clean,
                            List.of("curated", "auto"),
                            List.of(),
                            0.72,
                            0.75,
                            1,
                            now,
                            null,
                            null,
                            null,
                            MemoryStatus.ACTIVE,
                            now,
                            now);
                    context.upsertMemoryFact(fact);
                    written++;
                }
            }
            context.logInfo("Consolidated " + written + " semantic facts");
            return new WorkflowGraph.StepResult.Next(NODE_COMPACT, Map.of("factsConsolidated", written));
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
                    "compacted", true));
        }
    }
}
