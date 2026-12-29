package com.yovo.biz_agent.internal.kernel.tool;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ToolBatchDispatchResult;
import com.yovo.biz_agent.model.tool.ToolCallOutput;
import com.yovo.biz_agent.model.tool.ToolCallRequest;
import com.yovo.biz_agent.model.tool.ToolInvocationState;
import com.yovo.biz_agent.model.tool.ToolOutcome;
import com.yovo.biz_agent.model.tool.ToolRiskTier;

import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 验证因果保序读写屏障调度器：
 * <ul>
 *   <li>用闭锁严格证明同一连续只读段内 {@code readA / readB} 真并发；</li>
 *   <li>严格证明 {@code writeC} 必须等待 {@code readA/readB} 全部完成，且 {@code readD} 绝不越过 {@code writeC} 抢跑；</li>
 *   <li>验证并行并发上限、原始请求序号保序以及 HITL 挂起阻断后续段执行。</li>
 * </ul>
 */
public final class ToolBatchSchedulerTest {

    @Test
    public void partitionsReadsAndWritesIntoCausalBarrierSegments() {
        List<ToolCallRequest> calls = List.of(
                new ToolCallRequest("c1", "readA", "{}"),
                new ToolCallRequest("c2", "readB", "{}"),
                new ToolCallRequest("c3", "writeC", "{}"),
                new ToolCallRequest("c4", "readD", "{}"),
                new ToolCallRequest("c5", "writeE", "{}"));
        Set<String> readTools = Set.of("readA", "readB", "readD");

        List<ToolBatchScheduler.BarrierSegment> segments =
                ToolBatchScheduler.partition(calls, req -> readTools.contains(req.toolName()));

        assertEquals(4, segments.size());
        assertTrue(segments.get(0).parallelReadGroup());
        assertEquals(2, segments.get(0).calls().size());
        assertFalse(segments.get(1).parallelReadGroup());
        assertEquals("writeC", segments.get(1).calls().get(0).request().toolName());
        assertTrue(segments.get(2).parallelReadGroup());
        assertEquals("readD", segments.get(2).calls().get(0).request().toolName());
        assertFalse(segments.get(3).parallelReadGroup());
        assertEquals("writeE", segments.get(3).calls().get(0).request().toolName());
    }

    @Test
    public void runsConsecutiveReadsTrulyInParallelAndEnforcesStrictWriteBarrierOrder() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            ToolBatchScheduler scheduler = new ToolBatchScheduler(pool, 4);
            List<ToolCallRequest> calls = List.of(
                    new ToolCallRequest("c1", "readA", "{}"),
                    new ToolCallRequest("c2", "readB", "{}"),
                    new ToolCallRequest("c3", "writeC", "{}"),
                    new ToolCallRequest("c4", "readD", "{}"),
                    new ToolCallRequest("c5", "writeE", "{}"));
            Set<String> readTools = Set.of("readA", "readB", "readD");

            // 双向汇合闭锁：readA 和 readB 必须同时在途才能互相等到彼此放行，严格证明真并发
            CountDownLatch bothReadsEntered = new CountDownLatch(2);
            CountDownLatch readBFinishedFirst = new CountDownLatch(1);
            AtomicBoolean readsObservedConcurrent = new AtomicBoolean(false);
            AtomicBoolean writeCFinished = new AtomicBoolean(false);
            AtomicBoolean readDSawWriteCComplete = new AtomicBoolean(false);
            List<String> timeline = Collections.synchronizedList(new ArrayList<>());

            CountDownLatch batchDone = new CountDownLatch(1);
            AtomicReference<ToolBatchDispatchResult> resultRef = new AtomicReference<>();

            scheduler.schedule(
                    calls,
                    req -> readTools.contains(req.toolName()),
                    () -> false,
                    (req, cb) -> {
                        timeline.add("START:" + req.toolName());
                        if ("readA".equals(req.toolName()) || "readB".equals(req.toolName())) {
                            bothReadsEntered.countDown();
                            try {
                                boolean concurrent = bothReadsEntered.await(3, TimeUnit.SECONDS);
                                if (concurrent) {
                                    readsObservedConcurrent.set(true);
                                }
                                // 故意让 readB 先于 readA 结束，验证最终输出列表仍按原序 [c1, c2, ...] 返回
                                if ("readA".equals(req.toolName())) {
                                    readBFinishedFirst.await(2, TimeUnit.SECONDS);
                                }
                            } catch (InterruptedException ex) {
                                Thread.currentThread().interrupt();
                            }
                            timeline.add("END:" + req.toolName());
                            if ("readB".equals(req.toolName())) {
                                readBFinishedFirst.countDown();
                            }
                            cb.accept(new ToolBatchScheduler.StepResult.Done(okOutput(req)));
                            return;
                        }
                        if ("writeC".equals(req.toolName())) {
                            // 模拟写操作异步延迟，验证 readD 绝不会提前抢跑
                            pool.execute(() -> {
                                try {
                                    Thread.sleep(60L);
                                } catch (InterruptedException ex) {
                                    Thread.currentThread().interrupt();
                                }
                                writeCFinished.set(true);
                                timeline.add("END:writeC");
                                cb.accept(new ToolBatchScheduler.StepResult.Done(okOutput(req)));
                            });
                            return;
                        }
                        if ("readD".equals(req.toolName())) {
                            readDSawWriteCComplete.set(writeCFinished.get());
                            timeline.add("END:readD");
                            cb.accept(new ToolBatchScheduler.StepResult.Done(okOutput(req)));
                            return;
                        }
                        timeline.add("END:" + req.toolName());
                        cb.accept(new ToolBatchScheduler.StepResult.Done(okOutput(req)));
                    },
                    ToolBatchSchedulerTest::cancelledOutput,
                    res -> {
                        resultRef.set(res);
                        batchDone.countDown();
                    });

            assertTrue("Batch must complete without deadlock", batchDone.await(5, TimeUnit.SECONDS));
            assertTrue("readA and readB must run truly concurrently", readsObservedConcurrent.get());
            assertTrue("readD must strictly wait until writeC completes", readDSawWriteCComplete.get());

            int endReadA = timeline.indexOf("END:readA");
            int endReadB = timeline.indexOf("END:readB");
            int startWriteC = timeline.indexOf("START:writeC");
            int endWriteC = timeline.indexOf("END:writeC");
            int startReadD = timeline.indexOf("START:readD");
            int endReadD = timeline.indexOf("END:readD");
            int startWriteE = timeline.indexOf("START:writeE");

            assertTrue("writeC must start after both readA and readB finish",
                    startWriteC > endReadA && startWriteC > endReadB);
            assertTrue("readD must start after writeC finishes", startReadD > endWriteC);
            assertTrue("writeE must start after readD finishes", startWriteE > endReadD);

            assertTrue(resultRef.get() instanceof ToolBatchDispatchResult.Completed);
            List<ToolCallOutput> outputs = ((ToolBatchDispatchResult.Completed) resultRef.get()).outputs();
            assertEquals(5, outputs.size());
            assertEquals("c1", outputs.get(0).callId());
            assertEquals("c2", outputs.get(1).callId());
            assertEquals("c3", outputs.get(2).callId());
            assertEquals("c4", outputs.get(3).callId());
            assertEquals("c5", outputs.get(4).callId());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void respectsMaxParallelReadsBoundAndStopsAfterHitlSuspension() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            ToolBatchScheduler boundedScheduler = new ToolBatchScheduler(pool, 2);
            List<ToolCallRequest> sixReads = List.of(
                    new ToolCallRequest("r1", "read", "{}"),
                    new ToolCallRequest("r2", "read", "{}"),
                    new ToolCallRequest("r3", "read", "{}"),
                    new ToolCallRequest("r4", "read", "{}"),
                    new ToolCallRequest("r5", "read", "{}"),
                    new ToolCallRequest("r6", "read", "{}"));
            AtomicInteger active = new AtomicInteger(0);
            AtomicInteger peak = new AtomicInteger(0);
            CountDownLatch allDone = new CountDownLatch(1);

            boundedScheduler.schedule(
                    sixReads,
                    req -> true,
                    () -> false,
                    (req, cb) -> {
                        int cur = active.incrementAndGet();
                        peak.accumulateAndGet(cur, Math::max);
                        try {
                            Thread.sleep(30L);
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                        } finally {
                            active.decrementAndGet();
                        }
                        cb.accept(new ToolBatchScheduler.StepResult.Done(okOutput(req)));
                    },
                    ToolBatchSchedulerTest::cancelledOutput,
                    res -> allDone.countDown());

            assertTrue(allDone.await(5, TimeUnit.SECONDS));
            assertTrue("Peak parallel reads must never exceed bound 2, got " + peak.get(), peak.get() <= 2);
            assertEquals("Bound 2 should actually utilize concurrency", 2, peak.get());

            // 命中 HITL 审批挂起时，绝不能启动后续屏障段
            AtomicBoolean postSuspendExecuted = new AtomicBoolean(false);
            CountDownLatch suspendDone = new CountDownLatch(1);
            AtomicReference<ToolBatchDispatchResult> suspendResult = new AtomicReference<>();
            List<ToolCallRequest> mixed = List.of(
                    new ToolCallRequest("a", "readA", "{}"),
                    new ToolCallRequest("b", "writeHighRisk", "{}"),
                    new ToolCallRequest("c", "readAfter", "{}"));

            boundedScheduler.schedule(
                    mixed,
                    req -> req.toolName().startsWith("read"),
                    () -> false,
                    (req, cb) -> {
                        if ("writeHighRisk".equals(req.toolName())) {
                            PendingApproval ticket = new PendingApproval(
                                    "tk-1", "s1", "agent1", "b", "writeHighRisk", "{}",
                                    ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL, 1_000L);
                            cb.accept(new ToolBatchScheduler.StepResult.Suspended(ticket));
                            return;
                        }
                        if ("readAfter".equals(req.toolName())) {
                            postSuspendExecuted.set(true);
                        }
                        cb.accept(new ToolBatchScheduler.StepResult.Done(okOutput(req)));
                    },
                    ToolBatchSchedulerTest::cancelledOutput,
                    res -> {
                        suspendResult.set(res);
                        suspendDone.countDown();
                    });

            assertTrue(suspendDone.await(3, TimeUnit.SECONDS));
            assertFalse("Segment after suspended write must never start", postSuspendExecuted.get());
            assertTrue(suspendResult.get() instanceof ToolBatchDispatchResult.SuspendedForApproval);
            ToolBatchDispatchResult.SuspendedForApproval suspended =
                    (ToolBatchDispatchResult.SuspendedForApproval) suspendResult.get();
            assertEquals(1, suspended.tickets().size());
            assertEquals("tk-1", suspended.tickets().get(0).approvalId());
            assertEquals(1, suspended.alreadyDone().size());
            assertEquals("a", suspended.alreadyDone().get(0).callId());
            assertEquals(1, suspended.remainingCalls().size());
            assertEquals("c", suspended.remainingCalls().get(0).callId());
        } finally {
            pool.shutdownNow();
        }
    }

    private static ToolCallOutput okOutput(ToolCallRequest req) {
        return new ToolCallOutput(
                req.callId(), req.toolName(), ToolInvocationState.SUCCEEDED,
                ToolOutcome.Respond.json("{\"ok\":true}"), "{\"ok\":true}", null, 1L, 0);
    }

    private static ToolCallOutput cancelledOutput(ToolCallRequest req) {
        return new ToolCallOutput(
                req.callId(), req.toolName(), ToolInvocationState.CANCELLED,
                new ToolOutcome.Failure("TOOL_CANCELLED", "cancelled"),
                "{\"ok\":false,\"error\":\"TOOL_CANCELLED\"}", null, 0L, 0);
    }
}
