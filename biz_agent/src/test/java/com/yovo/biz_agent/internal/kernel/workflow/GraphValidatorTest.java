package com.yovo.biz_agent.internal.kernel.workflow;

import com.yovo.biz_agent.model.workflow.JoinPolicy;
import com.yovo.biz_agent.model.workflow.WorkflowValidationException;
import com.yovo.biz_agent.spi.WorkflowDefinition;
import com.yovo.biz_agent.spi.WorkflowNode;

import org.junit.Assert;
import org.junit.Test;

import java.util.List;

/** 验证工作流图编译期静态校验器对悬空边、缺入口、孤立节点、非法 Fork/Join 与 QUORUM 的拦截能力。 */
public final class GraphValidatorTest {

    private static final WorkflowNode NOOP = ctx -> WorkflowNode.StatePatch.empty();

    private final GraphValidator validator = new GraphValidator();

    @Test
    public void rejectsMissingEntryNode() {
        WorkflowDefinition graph = WorkflowDefinition.builder("graph.missing_entry")
                .addNode("a", NOOP)
                .addEdge("a", WorkflowDefinition.END)
                .buildUnchecked();

        GraphValidator.ValidationResult result = validator.validate(graph);
        Assert.assertFalse(result.valid());
        Assert.assertTrue(result.errors().stream().anyMatch(e -> e.contains("Entry node")));

        try {
            validator.validateOrThrow(graph);
            Assert.fail("Expected WorkflowValidationException");
        } catch (WorkflowValidationException expected) {
            Assert.assertFalse(expected.violations().isEmpty());
        }
    }

    @Test
    public void rejectsDanglingDirectAndConditionalEdges() {
        WorkflowDefinition graph = WorkflowDefinition.builder("graph.dangling")
                .addNode("start", NOOP)
                .addNode("router", NOOP)
                .setEntry("start")
                .addEdge("start", "ghost_node")
                .addConditionalEdge("router", state -> "missing_target", List.of("missing_target"))
                .buildUnchecked();

        GraphValidator.ValidationResult result = validator.validate(graph);
        Assert.assertFalse(result.valid());
        Assert.assertTrue(result.errors().stream().anyMatch(e -> e.contains("ghost_node")));
        Assert.assertTrue(result.errors().stream().anyMatch(e -> e.contains("missing_target")));
        Assert.assertTrue(result.errors().stream().anyMatch(e -> e.contains("Unreachable isolated node: router")));
    }

    @Test
    public void rejectsUnreachableIsolatedNode() {
        try {
            WorkflowDefinition.builder("graph.isolated")
                    .addNode("a", NOOP)
                    .addNode("orphan", NOOP)
                    .setEntry("a")
                    .addEdge("a", WorkflowDefinition.END)
                    .build();
            Assert.fail("Expected build() to reject isolated node");
        } catch (WorkflowValidationException ex) {
            Assert.assertTrue(ex.violations().stream().anyMatch(e -> e.contains("orphan")));
        }
    }

    @Test
    public void rejectsInvalidParallelForkJoinAndQuorum() {
        WorkflowDefinition invalidQuorum = WorkflowDefinition.builder("graph.bad_quorum")
                .addNode("start", NOOP)
                .addNode("b1", NOOP)
                .addNode("b2", NOOP)
                .addNode("join", NOOP)
                .setEntry("start")
                .addParallelFork("start", List.of("b1", "b2"), "join", JoinPolicy.QUORUM, 3)
                .addEdge("join", WorkflowDefinition.END)
                .buildUnchecked();

        GraphValidator.ValidationResult quorumResult = validator.validate(invalidQuorum);
        Assert.assertFalse(quorumResult.valid());
        Assert.assertTrue(quorumResult.errors().stream().anyMatch(e -> e.contains("QUORUM=3")));

        WorkflowDefinition missingJoin = WorkflowDefinition.builder("graph.missing_join")
                .addNode("start", NOOP)
                .addNode("b1", NOOP)
                .setEntry("start")
                .addParallelFork("start", List.of("b1", "missing_branch"), "missing_join", JoinPolicy.WAIT_ALL, 2)
                .buildUnchecked();

        GraphValidator.ValidationResult missingJoinResult = validator.validate(missingJoin);
        Assert.assertFalse(missingJoinResult.valid());
        Assert.assertTrue(missingJoinResult.errors().stream().anyMatch(e -> e.contains("missing_branch")));
        Assert.assertTrue(missingJoinResult.errors().stream().anyMatch(e -> e.contains("missing_join")));
    }

    @Test
    public void acceptsValidBoundedCycleWithDiagnosticWarning() {
        WorkflowDefinition cyclicGraph = WorkflowDefinition.builder("graph.loop")
                .addNode("step", NOOP)
                .setEntry("step")
                .addConditionalEdge("step", state -> WorkflowDefinition.END, List.of("step", WorkflowDefinition.END))
                .maxSupersteps(10)
                .build();

        GraphValidator.ValidationResult result = validator.validate(cyclicGraph);
        Assert.assertTrue(result.valid());
        Assert.assertTrue(result.errors().isEmpty());
        Assert.assertFalse(result.warnings().isEmpty());
        Assert.assertTrue(result.warnings().get(0).contains("maxSupersteps=10"));
    }
}
