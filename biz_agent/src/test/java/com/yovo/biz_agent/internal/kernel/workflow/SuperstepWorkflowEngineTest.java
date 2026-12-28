package com.yovo.biz_agent.internal.kernel.workflow;

import com.yovo.biz_agent.internal.port.AgentClock;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.workflow.JoinPolicy;
import com.yovo.biz_agent.model.workflow.NodeRetryPolicy;
import com.yovo.biz_agent.model.workflow.WorkflowCommand;
import com.yovo.biz_agent.model.workflow.WorkflowNodeState;
import com.yovo.biz_agent.model.workflow.WorkflowRunEvent;
import com.yovo.biz_agent.model.workflow.WorkflowRunState;
import com.yovo.biz_agent.model.workflow.WorkflowStateSnapshot;
import com.yovo.biz_agent.spi.StateReducer;
import com.yovo.biz_agent.spi.WorkflowDefinition;
import com.yovo.biz_agent.spi.WorkflowNode;

import org.junit.After;
import org.junit.Assert;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Superstep 状态图工作流引擎全链路测试：
 * 1. 并行扇出扇入 + ListAppend / MapMerge 确定性归约；
 * 2. 条件路由 + 有界循环及 maxSupersteps 越界保护；
 * 3. 一等 interrupt() 发布 PendingApproval + 跨引擎实例从磁盘 Checkpoint resume() 续跑；
 * 4. 节点超时与指数退避重试成功；
 * 5. 下游失败触发 Saga 逆序补偿栈；
 * 6. cancel(runId) 级联中断在途并行分支；
 * 7. 时间旅行从历史 Superstep 重放并注入新参数。
 */
public final class SuperstepWorkflowEngineTest {

    @Rule
    public TemporaryFolder temporaryFolder = new TemporaryFolder();

    private final List<SuperstepWorkflowEngine> enginesToClose = new ArrayList<>();

    @After
    public void tearDown() {
        for (SuperstepWorkflowEngine engine : enginesToClose) {
            engine.shutdown();
        }
        enginesToClose.clear();
    }

    private SuperstepWorkflowEngine track(SuperstepWorkflowEngine engine) {
        enginesToClose.add(engine);
        return engine;
    }

    private static AgentClock monotonicClock() {
        AtomicLong now = new AtomicLong(1_700_000_000L);
        return () -> now.addAndGet(10L);
    }

    @Test
    public void parallelFanOutFanInWithDeterministicListAppendAndMapMerge() throws Exception {
        SuperstepWorkflowEngine engine = track(SuperstepWorkflowEngine.builder()
                .clock(monotonicClock())
                .logger(AgentLogger.SILENT)
                .build());

        CountDownLatch bothBranchesEntered = new CountDownLatch(2);

        WorkflowDefinition graph = WorkflowDefinition.builder("graph.parallel.reduce")
                .addNode("prepare", ctx -> WorkflowNode.StatePatch.builder()
                        .put("events", List.of("prepared"))
                        .put("scores", Map.of("base", 10L))
                        .build())
                .addNode("branch_a", ctx -> {
                    bothBranchesEntered.countDown();
                    bothBranchesEntered.await(2, TimeUnit.SECONDS);
                    // 故意让 branch_a 晚于 branch_b 完成，验证最终归约顺序仍严格遵循声明顺序 [branch_a, branch_b]
                    Thread.sleep(40L);
                    return WorkflowNode.StatePatch.builder()
                            .put("events", List.of("from_a"))
                            .put("scores", Map.of("a", 20L, "shared", Map.of("aKey", true)))
                            .build();
                })
                .addNode("branch_b", ctx -> {
                    bothBranchesEntered.countDown();
                    bothBranchesEntered.await(2, TimeUnit.SECONDS);
                    return WorkflowNode.StatePatch.builder()
                            .put("events", List.of("from_b"))
                            .put("scores", Map.of("b", 30L, "shared", Map.of("bKey", 99L)))
                            .build();
                })
                .addNode("join", ctx -> {
                    @SuppressWarnings("unchecked")
                    List<Object> events = (List<Object>) ctx.state().get("events");
                    return WorkflowNode.StatePatch.of("summaryCount", (long) events.size());
                })
                .setEntry("prepare")
                .addParallelFork("prepare", List.of("branch_a", "branch_b"), "join", JoinPolicy.WAIT_ALL)
                .addEdge("join", WorkflowDefinition.END)
                .setReducer("events", StateReducer.listAppend())
                .setReducer("scores", StateReducer.mapMerge())
                .build();

        String runId = engine.start(graph, Map.of("seed", "ok"));
        WorkflowStateSnapshot snapshot = engine.awaitRun(runId, 5_000L);

        Assert.assertEquals(WorkflowRunState.COMPLETED, snapshot.state());
        Assert.assertEquals(List.of("prepared", "from_a", "from_b"), snapshot.typedState().get("events"));
        Assert.assertEquals(Long.valueOf(3L), snapshot.typedState().get("summaryCount"));

        @SuppressWarnings("unchecked")
        Map<String, Object> scores = (Map<String, Object>) snapshot.typedState().get("scores");
        Assert.assertEquals(Long.valueOf(10L), scores.get("base"));
        Assert.assertEquals(Long.valueOf(20L), scores.get("a"));
        Assert.assertEquals(Long.valueOf(30L), scores.get("b"));
        @SuppressWarnings("unchecked")
        Map<String, Object> shared = (Map<String, Object>) scores.get("shared");
        Assert.assertEquals(Boolean.TRUE, shared.get("aKey"));
        Assert.assertEquals(Long.valueOf(99L), shared.get("bKey"));
    }

    @Test
    public void conditionalRoutingBoundedLoopAndMaxSuperstepsProtection() throws Exception {
        SuperstepWorkflowEngine engine = track(SuperstepWorkflowEngine.builder()
                .clock(monotonicClock())
                .logger(AgentLogger.SILENT)
                .build());

        WorkflowDefinition boundedLoop = WorkflowDefinition.builder("graph.loop.bounded")
                .addNode("increment", ctx -> {
                    long count = ((Number) ctx.state().getOrDefault("count", 0L)).longValue();
                    return WorkflowNode.StatePatch.of("count", count + 1L);
                })
                .addNode("finish", ctx -> WorkflowNode.StatePatch.of("done", true))
                .setEntry("increment")
                .addConditionalEdge("increment", state -> {
                    long count = ((Number) state.getOrDefault("count", 0L)).longValue();
                    return count >= 3L ? "finish" : "increment";
                }, List.of("increment", "finish"))
                .addEdge("finish", WorkflowDefinition.END)
                .maxSupersteps(10)
                .build();

        String runId = engine.start(boundedLoop, Map.of("count", 0L));
        WorkflowStateSnapshot completed = engine.awaitRun(runId, 5_000L);
        Assert.assertEquals(WorkflowRunState.COMPLETED, completed.state());
        Assert.assertEquals(Long.valueOf(3L), completed.typedState().get("count"));
        Assert.assertEquals(Boolean.TRUE, completed.typedState().get("done"));
        Assert.assertEquals(4, completed.superstep());

        // 超出 maxSupersteps 时应安全转入 FAILED
        WorkflowDefinition infiniteLoop = WorkflowDefinition.builder("graph.loop.overflow")
                .addNode("spin", ctx -> {
                    long c = ((Number) ctx.state().getOrDefault("c", 0L)).longValue();
                    return WorkflowNode.StatePatch.of("c", c + 1L);
                })
                .setEntry("spin")
                .addConditionalEdge("spin", state -> "spin", List.of("spin", WorkflowDefinition.END))
                .maxSupersteps(3)
                .build();

        String overflowRunId = engine.start(infiniteLoop, Map.of());
        WorkflowStateSnapshot failed = engine.awaitRun(overflowRunId, 5_000L);
        Assert.assertEquals(WorkflowRunState.FAILED, failed.state());
        Assert.assertNotNull(failed.errorMessage());
        Assert.assertTrue(failed.errorMessage().contains("Max supersteps exceeded"));
    }

    @Test
    public void firstClassInterruptPublishesPendingApprovalAndResumesAcrossEngineRestart() throws Exception {
        Path checkpointDir = temporaryFolder.newFolder("wf_checkpoints").toPath();
        DurableWorkflowCheckpointStore diskStore1 = DurableWorkflowCheckpointStore.atomicFile(checkpointDir);
        List<PendingApproval> publishedApprovals = new CopyOnWriteArrayList<>();

        WorkflowDefinition graph = WorkflowDefinition.builder("graph.hitl.approval")
                .addNode("draft", ctx -> WorkflowNode.StatePatch.builder()
                        .put("amount", 1200L)
                        .put("currency", "USD")
                        .put("flags", List.of("high_value", "wire"))
                        .build())
                .addNode("human_gate", ctx -> {
                    Map<String, Object> decision = ctx.interrupt(
                            "Approve wire transfer of 1200 USD?",
                            "{\"type\":\"object\",\"required\":[\"approved\"]}");
                    boolean approved = Boolean.TRUE.equals(decision.get("approved"));
                    String reviewer = String.valueOf(decision.get("reviewer"));
                    return WorkflowNode.StatePatch.builder()
                            .put("approved", approved)
                            .put("reviewer", reviewer)
                            .build();
                })
                .addNode("execute_transfer", ctx -> WorkflowNode.StatePatch.of("transferStatus", "SETTLED"))
                .setEntry("draft")
                .addEdge("draft", "human_gate")
                .addEdge("human_gate", "execute_transfer")
                .addEdge("execute_transfer", WorkflowDefinition.END)
                .build();

        SuperstepWorkflowEngine engine1 = track(SuperstepWorkflowEngine.builder()
                .checkpointStore(diskStore1)
                .approvalPublisher(publishedApprovals::add)
                .clock(monotonicClock())
                .logger(AgentLogger.SILENT)
                .build());

        String runId = engine1.start(graph, Map.of("requester", "alice"));
        WorkflowStateSnapshot suspended = engine1.awaitRun(runId, 5_000L);

        Assert.assertEquals(WorkflowRunState.SUSPENDED_FOR_INPUT, suspended.state());
        Assert.assertNotNull(suspended.pendingInterrupt());
        Assert.assertEquals("human_gate", suspended.pendingInterrupt().nodeId());
        Assert.assertEquals(WorkflowNodeState.INTERRUPTED, suspended.nodeStates().get("human_gate"));
        Assert.assertEquals(1, publishedApprovals.size());
        PendingApproval ticket = publishedApprovals.get(0);
        Assert.assertEquals(suspended.pendingInterrupt().interruptId(), ticket.approvalId());
        Assert.assertEquals(ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL, ticket.riskTier());
        Assert.assertEquals(runId, ticket.sessionId());

        // 模拟进程重启：关闭 engine1，基于同一磁盘目录构造全新 engine2 从磁盘 Checkpoint 续跑
        engine1.shutdown();

        DurableWorkflowCheckpointStore diskStore2 = DurableWorkflowCheckpointStore.atomicFile(checkpointDir);
        SuperstepWorkflowEngine engine2 = track(SuperstepWorkflowEngine.builder()
                .checkpointStore(diskStore2)
                .clock(monotonicClock())
                .logger(AgentLogger.SILENT)
                .build());
        engine2.registerGraph(graph);

        engine2.resume(runId, new WorkflowCommand.Resume(
                ticket.approvalId(),
                Map.of("approved", true, "reviewer", "cfo_bob")));
        WorkflowStateSnapshot finished = engine2.awaitRun(runId, 5_000L);

        Assert.assertEquals(WorkflowRunState.COMPLETED, finished.state());
        Assert.assertEquals(Boolean.TRUE, finished.typedState().get("approved"));
        Assert.assertEquals("cfo_bob", finished.typedState().get("reviewer"));
        Assert.assertEquals("SETTLED", finished.typedState().get("transferStatus"));
        // 验证强类型在磁盘持久化往返后零失真
        Assert.assertEquals(Long.valueOf(1200L), finished.typedState().get("amount"));
        Assert.assertEquals(List.of("high_value", "wire"), finished.typedState().get("flags"));
    }

    @Test
    public void nodeTimeoutAndExponentialBackoffRetryEventuallySucceeds() throws Exception {
        SuperstepWorkflowEngine engine = track(SuperstepWorkflowEngine.builder()
                .clock(monotonicClock())
                .logger(AgentLogger.SILENT)
                .build());

        List<WorkflowRunEvent> events = new CopyOnWriteArrayList<>();
        AtomicInteger attempts = new AtomicInteger(0);

        WorkflowDefinition graph = WorkflowDefinition.builder("graph.retry.timeout")
                .addNode(
                        "flaky_call",
                        ctx -> {
                            int n = attempts.incrementAndGet();
                            if (n == 1) {
                                // 第 1 次触发节点超时
                                Thread.sleep(250L);
                            } else if (n == 2) {
                                // 第 2 次抛出可重试异常
                                throw new IllegalStateException("transient network error");
                            }
                            return WorkflowNode.StatePatch.of("succeededOnAttempt", (long) n);
                        },
                        NodeRetryPolicy.of(3, 25L, 2.0, 80L))
                .setEntry("flaky_call")
                .addEdge("flaky_call", WorkflowDefinition.END)
                .build();

        engine.subscribeRunEvents(null, events::add);
        String runId = engine.start(graph, Map.of());
        WorkflowStateSnapshot snapshot = engine.awaitRun(runId, 5_000L);

        Assert.assertEquals(WorkflowRunState.COMPLETED, snapshot.state());
        Assert.assertEquals(3, attempts.get());
        Assert.assertEquals(Long.valueOf(3L), snapshot.typedState().get("succeededOnAttempt"));
        long retryWaitCount = events.stream()
                .filter(e -> e instanceof WorkflowRunEvent.NodeStateChanged nsc
                        && nsc.newState() == WorkflowNodeState.RETRY_WAIT)
                .count();
        Assert.assertEquals(2L, retryWaitCount);
    }

    @Test
    public void downstreamFailureTriggersSagaReverseCompensationStack() throws Exception {
        SuperstepWorkflowEngine engine = track(SuperstepWorkflowEngine.builder()
                .clock(monotonicClock())
                .logger(AgentLogger.SILENT)
                .build());

        List<String> compensationOrder = Collections.synchronizedList(new ArrayList<>());
        List<WorkflowRunEvent> events = new CopyOnWriteArrayList<>();

        WorkflowDefinition graph = WorkflowDefinition.builder("graph.saga.rollback")
                .addNode(
                        "step_a_book_flight",
                        ctx -> WorkflowNode.StatePatch.of("flightId", "FL-101"),
                        NodeRetryPolicy.NO_RETRY,
                        (ctx, patch) -> compensationOrder.add("cancel_flight:" + patch.get("flightId")))
                .addNode(
                        "step_b_book_hotel",
                        ctx -> WorkflowNode.StatePatch.of("hotelId", "HT-202"),
                        NodeRetryPolicy.NO_RETRY,
                        (ctx, patch) -> compensationOrder.add("cancel_hotel:" + patch.get("hotelId")))
                .addNode(
                        "step_c_charge_card",
                        ctx -> {
                            throw new IllegalStateException("payment declined");
                        },
                        NodeRetryPolicy.of(2, 10L, 1.5, 1_000L))
                .setEntry("step_a_book_flight")
                .addEdge("step_a_book_flight", "step_b_book_hotel")
                .addEdge("step_b_book_hotel", "step_c_charge_card")
                .addEdge("step_c_charge_card", WorkflowDefinition.END)
                .enableSagaRollback(true)
                .build();

        engine.subscribeRunEvents(null, events::add);
        String runId = engine.start(graph, Map.of("tripId", "TR-9"));
        WorkflowStateSnapshot snapshot = engine.awaitRun(runId, 5_000L);

        Assert.assertEquals(WorkflowRunState.COMPENSATED, snapshot.state());
        Assert.assertEquals(
                List.of("cancel_hotel:HT-202", "cancel_flight:FL-101"),
                compensationOrder);

        boolean triggeredEventSeen = events.stream()
                .anyMatch(e -> e instanceof WorkflowRunEvent.CompensationTriggered ct
                        && ct.failedNodeId().equals("step_c_charge_card")
                        && ct.compensationNodeOrder().equals(List.of("step_b_book_hotel", "step_a_book_flight")));
        Assert.assertTrue(triggeredEventSeen);
    }

    @Test
    public void cancelCascadesTerminationToInFlightParallelBranches() throws Exception {
        SuperstepWorkflowEngine engine = track(SuperstepWorkflowEngine.builder()
                .clock(monotonicClock())
                .logger(AgentLogger.SILENT)
                .build());

        CountDownLatch branchesStarted = new CountDownLatch(2);
        CountDownLatch branchesInterrupted = new CountDownLatch(2);

        WorkflowNode blockingBranch = ctx -> {
            branchesStarted.countDown();
            try {
                Thread.sleep(10_000L);
                return WorkflowNode.StatePatch.empty();
            } catch (InterruptedException ex) {
                branchesInterrupted.countDown();
                throw ex;
            }
        };

        WorkflowDefinition graph = WorkflowDefinition.builder("graph.cancel.parallel")
                .addNode("start", ctx -> WorkflowNode.StatePatch.empty())
                .addNode("slow_a", blockingBranch)
                .addNode("slow_b", blockingBranch)
                .addNode("join", ctx -> WorkflowNode.StatePatch.empty())
                .setEntry("start")
                .addParallelFork("start", List.of("slow_a", "slow_b"), "join", JoinPolicy.WAIT_ALL)
                .addEdge("join", WorkflowDefinition.END)
                .build();

        String runId = engine.start(graph, Map.of());
        Assert.assertTrue("Both branches should start", branchesStarted.await(3, TimeUnit.SECONDS));

        engine.cancel(runId, "user_aborted");
        WorkflowStateSnapshot snapshot = engine.awaitRun(runId, 5_000L);

        Assert.assertEquals(WorkflowRunState.CANCELLED, snapshot.state());
        Assert.assertEquals("user_aborted", snapshot.errorMessage());
        Assert.assertTrue("In-flight branches should be interrupted",
                branchesInterrupted.await(3, TimeUnit.SECONDS));
    }

    @Test
    public void timeTravelForkFromHistoricalSuperstepReplaysWithOverrides() throws Exception {
        DurableWorkflowCheckpointStore store = DurableWorkflowCheckpointStore.inMemory();
        SuperstepWorkflowEngine engine = track(SuperstepWorkflowEngine.builder()
                .checkpointStore(store)
                .clock(monotonicClock())
                .logger(AgentLogger.SILENT)
                .build());

        WorkflowDefinition graph = WorkflowDefinition.builder("graph.timetravel")
                .addNode("step1", ctx -> {
                    long base = ((Number) ctx.state().get("base")).longValue();
                    return WorkflowNode.StatePatch.of("afterStep1", base * 2L);
                })
                .addNode("step2", ctx -> {
                    long after1 = ((Number) ctx.state().get("afterStep1")).longValue();
                    long multiplier = ((Number) ctx.state().getOrDefault("multiplier", 3L)).longValue();
                    return WorkflowNode.StatePatch.of("finalScore", after1 * multiplier);
                })
                .setEntry("step1")
                .addEdge("step1", "step2")
                .addEdge("step2", WorkflowDefinition.END)
                .build();

        String originalRunId = engine.start(graph, Map.of("base", 5L, "multiplier", 3L));
        WorkflowStateSnapshot originalFinal = engine.awaitRun(originalRunId, 5_000L);
        Assert.assertEquals(WorkflowRunState.COMPLETED, originalFinal.state());
        Assert.assertEquals(Long.valueOf(30L), originalFinal.typedState().get("finalScore"));

        // 从 Superstep 1（step1 完成、step2 尚未执行）时间旅行分叉，修改 multiplier=10
        WorkflowStateSnapshot step1Snapshot = engine.getRunSnapshotAtSuperstep(originalRunId, 1);
        Assert.assertNotNull(step1Snapshot);
        Assert.assertEquals(Long.valueOf(10L), step1Snapshot.typedState().get("afterStep1"));

        String forkedRunId = engine.forkFromSuperstep(originalRunId, 1, Map.of("multiplier", 10L));
        Assert.assertNotEquals(originalRunId, forkedRunId);

        WorkflowStateSnapshot forkedFinal = engine.awaitRun(forkedRunId, 5_000L);
        Assert.assertEquals(WorkflowRunState.COMPLETED, forkedFinal.state());
        Assert.assertEquals(Long.valueOf(10L), forkedFinal.typedState().get("afterStep1"));
        Assert.assertEquals(Long.valueOf(100L), forkedFinal.typedState().get("finalScore"));

        // 原运行历史快照不受分叉影响
        WorkflowStateSnapshot originalStillIntact = engine.getRunSnapshot(originalRunId);
        Assert.assertNotNull(originalStillIntact);
        Assert.assertEquals(Long.valueOf(30L), originalStillIntact.typedState().get("finalScore"));
        Assert.assertEquals(2, engine.listRuns().size());
    }
}
