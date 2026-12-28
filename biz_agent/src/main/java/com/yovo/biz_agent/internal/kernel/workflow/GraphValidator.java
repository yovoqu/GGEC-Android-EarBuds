package com.yovo.biz_agent.internal.kernel.workflow;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.model.workflow.WorkflowValidationException;
import com.yovo.biz_agent.spi.WorkflowDefinition;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * 工作流图编译期静态校验器：
 * 校验入口存在性、无悬空边、无不可达孤立节点、Parallel Fork/Join 配对合法性与 QUORUM 合法性，
 * 并检测图内有界循环给出诊断告警。
 */
public final class GraphValidator {

    public record ValidationResult(
            boolean valid,
            @NonNull List<String> errors,
            @NonNull List<String> warnings) {
        public ValidationResult {
            errors = List.copyOf(Objects.requireNonNull(errors, "errors"));
            warnings = List.copyOf(Objects.requireNonNull(warnings, "warnings"));
        }
    }

    @NonNull
    public ValidationResult validate(@NonNull WorkflowDefinition graph) {
        Objects.requireNonNull(graph, "graph");
        List<String> errors = new ArrayList<>(graph.validateStructure());
        List<String> warnings = new ArrayList<>();

        if (errors.isEmpty()) {
            detectCycles(graph, warnings);
        }
        return new ValidationResult(errors.isEmpty(), errors, warnings);
    }

    public void validateOrThrow(@NonNull WorkflowDefinition graph) {
        ValidationResult result = validate(graph);
        if (!result.valid()) {
            throw new WorkflowValidationException(result.errors());
        }
    }

    private void detectCycles(@NonNull WorkflowDefinition graph, @NonNull List<String> warnings) {
        // 0 = unvisited, 1 = visiting, 2 = visited
        Map<String, Integer> color = new HashMap<>();
        Set<String> reportedCycles = new LinkedHashSet<>();

        String entry = graph.entryNodeId();
        if (entry != null) {
            dfs(graph, entry, color, reportedCycles, warnings);
        }
    }

    private void dfs(
            @NonNull WorkflowDefinition graph,
            @NonNull String vertex,
            @NonNull Map<String, Integer> color,
            @NonNull Set<String> reportedCycles,
            @NonNull List<String> warnings) {
        color.put(vertex, 1);
        for (String next : outgoingVertices(graph, vertex)) {
            if (WorkflowDefinition.END.equals(next)) {
                continue;
            }
            int state = color.getOrDefault(next, 0);
            if (state == 1) {
                if (reportedCycles.add(vertex + "->" + next)) {
                    warnings.add("Cycle detected on edge '" + vertex + "' -> '" + next
                            + "'; execution will be bounded by maxSupersteps=" + graph.maxSupersteps());
                }
            } else if (state == 0) {
                dfs(graph, next, color, reportedCycles, warnings);
            }
        }
        color.put(vertex, 2);
    }

    @NonNull
    private List<String> outgoingVertices(@NonNull WorkflowDefinition graph, @NonNull String vertex) {
        List<String> next = new ArrayList<>();
        WorkflowDefinition.ParallelForkSpec fork = graph.parallelForkOf(vertex);
        if (fork != null) {
            next.addAll(fork.branchNodeIds());
            next.add(fork.joinNodeId());
        }
        List<String> direct = graph.directEdges().get(vertex);
        if (direct != null) {
            next.addAll(direct);
        }
        WorkflowDefinition.ConditionalEdge cond = graph.conditionalEdgeOf(vertex);
        if (cond != null) {
            next.addAll(cond.declaredTargets());
        }
        return Collections.unmodifiableList(next);
    }
}
