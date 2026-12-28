package com.yovo.biz_agent.spi;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.model.workflow.JoinPolicy;
import com.yovo.biz_agent.model.workflow.NodeRetryPolicy;
import com.yovo.biz_agent.model.workflow.WorkflowValidationException;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 声明式 Superstep 状态图工作流定义。
 * 支持普通边、条件路由、并行扇出/扇入（WAIT_ALL / WAIT_ANY / QUORUM）、强类型 StateReducer、
 * 有界循环保护与 Saga 逆序补偿；{@link WorkflowGraphBuilder#build()} 内建编译期静态图校验。
 */
public final class WorkflowDefinition {

    /** 显式终态节点标识。 */
    public static final String END = "__END__";

    public static final int DEFAULT_MAX_SUPERSTEPS = 64;

    private final String graphId;
    @Nullable
    private final String entryNodeId;
    private final Map<String, NodeSpec> nodes;
    private final Map<String, List<String>> directEdges;
    private final Map<String, ConditionalEdge> conditionalEdges;
    private final Map<String, ParallelForkSpec> parallelForks;
    private final Map<String, StateReducer> reducers;
    private final int maxSupersteps;
    private final boolean sagaRollbackEnabled;

    private WorkflowDefinition(
            @NonNull String graphId,
            @Nullable String entryNodeId,
            @NonNull Map<String, NodeSpec> nodes,
            @NonNull Map<String, List<String>> directEdges,
            @NonNull Map<String, ConditionalEdge> conditionalEdges,
            @NonNull Map<String, ParallelForkSpec> parallelForks,
            @NonNull Map<String, StateReducer> reducers,
            int maxSupersteps,
            boolean sagaRollbackEnabled) {
        this.graphId = Objects.requireNonNull(graphId, "graphId");
        this.entryNodeId = entryNodeId;
        this.nodes = Collections.unmodifiableMap(new LinkedHashMap<>(nodes));
        Map<String, List<String>> copiedEdges = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : directEdges.entrySet()) {
            copiedEdges.put(entry.getKey(), List.copyOf(entry.getValue()));
        }
        this.directEdges = Collections.unmodifiableMap(copiedEdges);
        this.conditionalEdges = Collections.unmodifiableMap(new LinkedHashMap<>(conditionalEdges));
        this.parallelForks = Collections.unmodifiableMap(new LinkedHashMap<>(parallelForks));
        this.reducers = Collections.unmodifiableMap(new LinkedHashMap<>(reducers));
        this.maxSupersteps = maxSupersteps;
        this.sagaRollbackEnabled = sagaRollbackEnabled;
    }

    @NonNull
    public static WorkflowGraphBuilder builder(@NonNull String graphId) {
        return new WorkflowGraphBuilder(graphId);
    }

    @NonNull
    public String graphId() {
        return graphId;
    }

    @Nullable
    public String entryNodeId() {
        return entryNodeId;
    }

    @NonNull
    public Map<String, NodeSpec> nodes() {
        return nodes;
    }

    public boolean hasNode(@NonNull String nodeId) {
        return nodes.containsKey(nodeId);
    }

    @NonNull
    public NodeSpec requireNode(@NonNull String nodeId) {
        NodeSpec spec = nodes.get(nodeId);
        if (spec == null) {
            throw new IllegalArgumentException("Unknown workflow node: " + nodeId + " in graph " + graphId);
        }
        return spec;
    }

    @NonNull
    public Map<String, List<String>> directEdges() {
        return directEdges;
    }

    @Nullable
    public String directTargetOf(@NonNull String fromNodeId) {
        List<String> targets = directEdges.get(fromNodeId);
        if (targets == null || targets.isEmpty()) {
            return null;
        }
        return targets.get(0);
    }

    @NonNull
    public Map<String, ConditionalEdge> conditionalEdges() {
        return conditionalEdges;
    }

    @Nullable
    public ConditionalEdge conditionalEdgeOf(@NonNull String fromNodeId) {
        return conditionalEdges.get(fromNodeId);
    }

    @NonNull
    public Map<String, ParallelForkSpec> parallelForks() {
        return parallelForks;
    }

    @Nullable
    public ParallelForkSpec parallelForkOf(@NonNull String forkId) {
        return parallelForks.get(forkId);
    }

    @Nullable
    public ParallelForkSpec findForkByBranches(@NonNull Set<String> activeNodeIds) {
        if (activeNodeIds.isEmpty()) {
            return null;
        }
        for (ParallelForkSpec fork : parallelForks.values()) {
            if (fork.branchNodeIds().size() == activeNodeIds.size()
                    && activeNodeIds.containsAll(fork.branchNodeIds())) {
                return fork;
            }
        }
        return null;
    }

    @NonNull
    public Map<String, StateReducer> reducers() {
        return reducers;
    }

    @NonNull
    public StateReducer reducerFor(@NonNull String stateKey) {
        StateReducer reducer = reducers.get(stateKey);
        return reducer != null ? reducer : StateReducer.lastWriteWins();
    }

    public int maxSupersteps() {
        return maxSupersteps;
    }

    public boolean sagaRollbackEnabled() {
        return sagaRollbackEnabled;
    }

    /** 静态图校验：供 {@link WorkflowGraphBuilder#build()} 内建编译校验复用，零 internal 依赖。 */
    @NonNull
    public List<String> validateStructure() {
        List<String> violations = new ArrayList<>();
        if (graphId.isBlank()) {
            violations.add("graphId must not be blank");
        }
        if (maxSupersteps < 1) {
            violations.add("maxSupersteps must be >= 1, got " + maxSupersteps);
        }
        if (nodes.isEmpty()) {
            violations.add("Graph must declare at least one node");
        }
        for (String nodeId : nodes.keySet()) {
            if (nodeId.isBlank()) {
                violations.add("Node ID must not be blank");
            } else if (END.equals(nodeId)) {
                violations.add("Node ID must not use reserved terminal name: " + END);
            }
        }
        if (entryNodeId == null || entryNodeId.isBlank()) {
            violations.add("Entry node must be set via setEntry(...)");
        } else if (!nodes.containsKey(entryNodeId) && !parallelForks.containsKey(entryNodeId)) {
            violations.add("Entry node does not exist: " + entryNodeId);
        }

        // 校验 ParallelForkSpec
        Map<String, String> branchOwnerFork = new HashMap<>();
        for (ParallelForkSpec fork : parallelForks.values()) {
            String forkId = fork.forkId();
            if (forkId.isBlank() || END.equals(forkId)) {
                violations.add("Invalid parallel forkId: " + forkId);
            }
            if (fork.branchNodeIds().isEmpty()) {
                violations.add("Parallel fork '" + forkId + "' must declare at least one branch node");
            }
            Set<String> uniqueBranches = new LinkedHashSet<>();
            for (String branchId : fork.branchNodeIds()) {
                if (!uniqueBranches.add(branchId)) {
                    violations.add("Parallel fork '" + forkId + "' has duplicate branch node: " + branchId);
                }
                if (!nodes.containsKey(branchId)) {
                    violations.add("Parallel fork '" + forkId + "' references unknown branch node: " + branchId);
                }
                if (branchId.equals(forkId)) {
                    violations.add("Parallel fork '" + forkId + "' branch cannot equal forkId");
                }
                if (branchId.equals(fork.joinNodeId())) {
                    violations.add("Parallel fork '" + forkId + "' branch '" + branchId + "' cannot equal joinId");
                }
                String existingOwner = branchOwnerFork.putIfAbsent(branchId, forkId);
                if (existingOwner != null && !existingOwner.equals(forkId)) {
                    violations.add("Branch node '" + branchId + "' belongs to multiple parallel forks: "
                            + existingOwner + " and " + forkId);
                }
            }
            if (!nodes.containsKey(fork.joinNodeId())) {
                violations.add("Parallel fork '" + forkId + "' references unknown join node: " + fork.joinNodeId());
            }
            if (fork.joinPolicy() == JoinPolicy.QUORUM) {
                if (fork.quorum() < 1 || fork.quorum() > fork.branchNodeIds().size()) {
                    violations.add("Parallel fork '" + forkId + "' has invalid QUORUM=" + fork.quorum()
                            + " for branch count=" + fork.branchNodeIds().size());
                }
            } else if (fork.quorum() < 0) {
                violations.add("Parallel fork '" + forkId + "' has negative quorum=" + fork.quorum());
            }
        }

        // 校验普通边
        for (Map.Entry<String, List<String>> entry : directEdges.entrySet()) {
            String from = entry.getKey();
            List<String> targets = entry.getValue();
            if (!nodes.containsKey(from)) {
                violations.add("Dangling edge source node does not exist: " + from);
            }
            if (parallelForks.containsKey(from)) {
                violations.add("Node '" + from + "' cannot declare both direct edge and parallel fork");
            }
            if (conditionalEdges.containsKey(from)) {
                violations.add("Node '" + from + "' cannot declare both direct edge and conditional edge");
            }
            if (targets.size() > 1) {
                violations.add("Node '" + from + "' has multiple direct edges " + targets
                        + "; use addParallelFork or addConditionalEdge instead");
            }
            String ownerForkId = branchOwnerFork.get(from);
            for (String to : targets) {
                if (!isValidTarget(to)) {
                    violations.add("Dangling edge from '" + from + "' to unknown target: " + to);
                }
                if (ownerForkId != null) {
                    ParallelForkSpec ownerFork = parallelForks.get(ownerForkId);
                    if (ownerFork != null && !ownerFork.joinNodeId().equals(to)) {
                        violations.add("Parallel branch '" + from + "' of fork '" + ownerForkId
                                + "' must converge to join '" + ownerFork.joinNodeId()
                                + "' instead of '" + to + "'");
                    }
                }
            }
        }

        // 校验条件边
        for (ConditionalEdge cond : conditionalEdges.values()) {
            String from = cond.fromNodeId();
            if (!nodes.containsKey(from)) {
                violations.add("Dangling conditional edge source node does not exist: " + from);
            }
            if (parallelForks.containsKey(from)) {
                violations.add("Node '" + from + "' cannot declare both conditional edge and parallel fork");
            }
            if (branchOwnerFork.containsKey(from)) {
                violations.add("Parallel branch node '" + from + "' cannot declare conditional edge away from join");
            }
            if (cond.declaredTargets().isEmpty()) {
                violations.add("Conditional edge from '" + from + "' must declare at least one target");
            }
            for (String target : cond.declaredTargets()) {
                if (!isValidTarget(target)) {
                    violations.add("Dangling conditional edge from '" + from + "' to unknown target: " + target);
                }
            }
        }

        // 可达性校验（禁止孤立不可达节点）
        if (entryNodeId != null && (nodes.containsKey(entryNodeId) || parallelForks.containsKey(entryNodeId))) {
            Set<String> visited = new LinkedHashSet<>();
            Deque<String> queue = new ArrayDeque<>();
            visited.add(entryNodeId);
            queue.add(entryNodeId);
            while (!queue.isEmpty()) {
                String current = queue.poll();
                ParallelForkSpec fork = parallelForks.get(current);
                if (fork != null) {
                    for (String branch : fork.branchNodeIds()) {
                        if (nodes.containsKey(branch) && visited.add(branch)) {
                            queue.add(branch);
                        }
                    }
                    if (nodes.containsKey(fork.joinNodeId()) && visited.add(fork.joinNodeId())) {
                        queue.add(fork.joinNodeId());
                    }
                }
                List<String> nextDirect = directEdges.get(current);
                if (nextDirect != null) {
                    for (String target : nextDirect) {
                        if (!END.equals(target) && (nodes.containsKey(target) || parallelForks.containsKey(target))
                                && visited.add(target)) {
                            queue.add(target);
                        }
                    }
                }
                ConditionalEdge cond = conditionalEdges.get(current);
                if (cond != null) {
                    for (String target : cond.declaredTargets()) {
                        if (!END.equals(target) && (nodes.containsKey(target) || parallelForks.containsKey(target))
                                && visited.add(target)) {
                            queue.add(target);
                        }
                    }
                }
            }
            for (String nodeId : nodes.keySet()) {
                if (!visited.contains(nodeId)) {
                    violations.add("Unreachable isolated node: " + nodeId);
                }
            }
            for (String forkId : parallelForks.keySet()) {
                if (!visited.contains(forkId)) {
                    violations.add("Unreachable parallel fork: " + forkId);
                }
            }
        }

        return Collections.unmodifiableList(violations);
    }

    private boolean isValidTarget(@NonNull String target) {
        return END.equals(target) || nodes.containsKey(target) || parallelForks.containsKey(target);
    }

    public record NodeSpec(
            @NonNull String nodeId,
            @NonNull WorkflowNode node,
            @NonNull NodeRetryPolicy retryPolicy,
            @Nullable WorkflowNode.CompensationHandler compensationHandler) {
        public NodeSpec {
            Objects.requireNonNull(nodeId, "nodeId");
            Objects.requireNonNull(node, "node");
            Objects.requireNonNull(retryPolicy, "retryPolicy");
        }
    }

    @FunctionalInterface
    public interface RouterFunction {
        @NonNull
        String route(@NonNull Map<String, Object> state);
    }

    public record ConditionalEdge(
            @NonNull String fromNodeId,
            @NonNull RouterFunction router,
            @NonNull Set<String> declaredTargets) {
        public ConditionalEdge {
            Objects.requireNonNull(fromNodeId, "fromNodeId");
            Objects.requireNonNull(router, "router");
            declaredTargets = Collections.unmodifiableSet(
                    new LinkedHashSet<>(Objects.requireNonNull(declaredTargets, "declaredTargets")));
        }
    }

    public record ParallelForkSpec(
            @NonNull String forkId,
            @NonNull List<String> branchNodeIds,
            @NonNull String joinNodeId,
            @NonNull JoinPolicy joinPolicy,
            int quorum) {
        public ParallelForkSpec {
            Objects.requireNonNull(forkId, "forkId");
            branchNodeIds = List.copyOf(Objects.requireNonNull(branchNodeIds, "branchNodeIds"));
            Objects.requireNonNull(joinNodeId, "joinNodeId");
            Objects.requireNonNull(joinPolicy, "joinPolicy");
        }
    }

    /** 声明式工作流图 DSL 构建器。 */
    public static final class WorkflowGraphBuilder {

        private final String graphId;
        @Nullable
        private String entryNodeId;
        private final Map<String, NodeSpec> nodes = new LinkedHashMap<>();
        private final Map<String, List<String>> directEdges = new LinkedHashMap<>();
        private final Map<String, ConditionalEdge> conditionalEdges = new LinkedHashMap<>();
        private final Map<String, ParallelForkSpec> parallelForks = new LinkedHashMap<>();
        private final Map<String, StateReducer> reducers = new LinkedHashMap<>();
        private int maxSupersteps = DEFAULT_MAX_SUPERSTEPS;
        private boolean sagaRollbackEnabled = false;

        public WorkflowGraphBuilder(@NonNull String graphId) {
            this.graphId = Objects.requireNonNull(graphId, "graphId");
        }

        @NonNull
        public WorkflowGraphBuilder addNode(@NonNull String nodeId, @NonNull WorkflowNode node) {
            Objects.requireNonNull(nodeId, "nodeId");
            Objects.requireNonNull(node, "node");
            return addNode(nodeId, node, node.retryPolicy(), node.compensationHandler());
        }

        @NonNull
        public WorkflowGraphBuilder addNode(
                @NonNull String nodeId,
                @NonNull WorkflowNode node,
                @NonNull NodeRetryPolicy retryPolicy) {
            Objects.requireNonNull(node, "node");
            return addNode(nodeId, node, retryPolicy, node.compensationHandler());
        }

        @NonNull
        public WorkflowGraphBuilder addNode(
                @NonNull String nodeId,
                @NonNull WorkflowNode node,
                @NonNull NodeRetryPolicy retryPolicy,
                @Nullable WorkflowNode.CompensationHandler compensationHandler) {
            Objects.requireNonNull(nodeId, "nodeId");
            Objects.requireNonNull(node, "node");
            Objects.requireNonNull(retryPolicy, "retryPolicy");
            if (nodes.containsKey(nodeId)) {
                throw new IllegalArgumentException("Duplicate workflow node ID: " + nodeId);
            }
            nodes.put(nodeId, new NodeSpec(nodeId, node, retryPolicy, compensationHandler));
            return this;
        }

        @NonNull
        public WorkflowGraphBuilder addEdge(@NonNull String fromNodeId, @NonNull String toNodeId) {
            Objects.requireNonNull(fromNodeId, "fromNodeId");
            Objects.requireNonNull(toNodeId, "toNodeId");
            directEdges.computeIfAbsent(fromNodeId, k -> new ArrayList<>()).add(toNodeId);
            return this;
        }

        @NonNull
        public WorkflowGraphBuilder addConditionalEdge(
                @NonNull String fromNodeId,
                @NonNull RouterFunction routerFn,
                @NonNull Collection<String> declaredTargets) {
            Objects.requireNonNull(fromNodeId, "fromNodeId");
            Objects.requireNonNull(routerFn, "routerFn");
            Objects.requireNonNull(declaredTargets, "declaredTargets");
            if (conditionalEdges.containsKey(fromNodeId)) {
                throw new IllegalArgumentException("Duplicate conditional edge on node: " + fromNodeId);
            }
            conditionalEdges.put(fromNodeId, new ConditionalEdge(
                    fromNodeId, routerFn, new LinkedHashSet<>(declaredTargets)));
            return this;
        }

        @NonNull
        public WorkflowGraphBuilder addParallelFork(
                @NonNull String forkId,
                @NonNull List<String> branchNodeIds,
                @NonNull String joinId,
                @NonNull JoinPolicy joinPolicy,
                int quorum) {
            Objects.requireNonNull(forkId, "forkId");
            Objects.requireNonNull(branchNodeIds, "branchNodeIds");
            Objects.requireNonNull(joinId, "joinId");
            Objects.requireNonNull(joinPolicy, "joinPolicy");
            if (parallelForks.containsKey(forkId)) {
                throw new IllegalArgumentException("Duplicate parallel fork ID: " + forkId);
            }
            parallelForks.put(forkId, new ParallelForkSpec(forkId, branchNodeIds, joinId, joinPolicy, quorum));
            return this;
        }

        @NonNull
        public WorkflowGraphBuilder addParallelFork(
                @NonNull String forkId,
                @NonNull List<String> branchNodeIds,
                @NonNull String joinId,
                @NonNull JoinPolicy joinPolicy) {
            int defaultQuorum = switch (joinPolicy) {
                case WAIT_ALL -> branchNodeIds.size();
                case WAIT_ANY -> 1;
                case QUORUM -> 0;
            };
            return addParallelFork(forkId, branchNodeIds, joinId, joinPolicy, defaultQuorum);
        }

        @NonNull
        public WorkflowGraphBuilder setEntry(@NonNull String nodeId) {
            this.entryNodeId = Objects.requireNonNull(nodeId, "nodeId");
            return this;
        }

        @NonNull
        public WorkflowGraphBuilder setReducer(@NonNull String key, @NonNull StateReducer reducer) {
            Objects.requireNonNull(key, "key");
            Objects.requireNonNull(reducer, "reducer");
            reducers.put(key, reducer);
            return this;
        }

        @NonNull
        public WorkflowGraphBuilder maxSupersteps(int maxSupersteps) {
            this.maxSupersteps = maxSupersteps;
            return this;
        }

        @NonNull
        public WorkflowGraphBuilder enableSagaRollback(boolean enabled) {
            this.sagaRollbackEnabled = enabled;
            return this;
        }

        /** 编译并执行静态图校验；存在任何结构缺陷时抛出 {@link WorkflowValidationException}。 */
        @NonNull
        public WorkflowDefinition build() {
            WorkflowDefinition graph = buildUnchecked();
            List<String> violations = graph.validateStructure();
            if (!violations.isEmpty()) {
                throw new WorkflowValidationException(violations);
            }
            return graph;
        }

        /** 构造未抛出异常的图实例，供外部校验器（如 {@code GraphValidator}）采集完整诊断报告。 */
        @NonNull
        public WorkflowDefinition buildUnchecked() {
            return new WorkflowDefinition(
                    graphId,
                    entryNodeId,
                    nodes,
                    directEdges,
                    conditionalEdges,
                    parallelForks,
                    reducers,
                    maxSupersteps,
                    sagaRollbackEnabled);
        }
    }
}
