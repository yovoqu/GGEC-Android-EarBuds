package com.yovo.biz_agent.internal.kernel.core;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.model.run.RunBudget;
import com.yovo.biz_agent.model.session.AgentError;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.tool.ToolInvocationState;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

public final class CancellationScopeAndBudgetTest {

    @Test
    public void cancellationScopeCascadesSynchronouslyAcrossHierarchyAndPreventsLeaks() {
        CancellationScope root = CancellationScope.root("root-run");
        CancellationScope childA = root.createChild("child-a");
        CancellationScope grandChild = childA.createChild("grand-child");
        CancellationScope childB = root.createChild("child-b");

        List<String> cancelLog = new ArrayList<>();
        AtomicInteger closeableClosed = new AtomicInteger(0);

        root.registerCancelable(() -> cancelLog.add("root-res"));
        childA.registerCancelable(() -> cancelLog.add("childA-res"));
        grandChild.registerCancelable(() -> cancelLog.add("grandChild-res"));
        childB.registerCloseable(closeableClosed::incrementAndGet);

        // 正常关闭的子节点应自动从父节点卸载，且不触发取消
        CancellationScope ephemeral = root.createChild("ephemeral");
        AtomicInteger ephemeralCancelled = new AtomicInteger(0);
        AgentSubscription ephemeralHandle = ephemeral.registerCancelable(ephemeralCancelled::incrementAndGet);
        assertEquals(1, ephemeral.activeCancelableCount());
        ephemeralHandle.cancel();
        assertEquals(0, ephemeral.activeCancelableCount());
        ephemeral.close();
        assertEquals(2, root.activeChildCount());

        // 父级取消：同步原子级联至全部子/孙节点与句柄
        root.cancel("user_abort");
        assertTrue(root.isCancelled());
        assertTrue(childA.isCancelled());
        assertTrue(grandChild.isCancelled());
        assertTrue(childB.isCancelled());
        assertFalse(ephemeral.isCancelled());
        assertEquals(0, ephemeralCancelled.get());

        assertEquals("user_abort", root.cancellationReason());
        assertEquals("user_abort", grandChild.cancellationReason());
        assertEquals(1, closeableClosed.get());
        assertTrue(cancelLog.contains("root-res"));
        assertTrue(cancelLog.contains("childA-res"));
        assertTrue(cancelLog.contains("grandChild-res"));
        assertEquals(0, root.activeChildCount());
        assertEquals(0, root.activeCancelableCount());

        // 幂等校验：二次取消不重复触发回调，且保持首次取消原因
        int logSizeBefore = cancelLog.size();
        root.cancel("second_reason");
        assertEquals(logSizeBefore, cancelLog.size());
        assertEquals("user_abort", root.cancellationReason());

        // 向已取消 Scope 注册新句柄或派生子节点必须立即触发/返回已取消态
        AtomicInteger lateFired = new AtomicInteger(0);
        root.registerCancelable(lateFired::incrementAndGet);
        assertEquals(1, lateFired.get());
        CancellationScope lateChild = root.createChild("late");
        assertTrue(lateChild.isCancelled());
        assertEquals("user_abort", lateChild.cancellationReason());
    }

    @Test
    public void budgetGovernorEnforcesStepsToolsTokensHandoffsAndWallTime() {
        AtomicLong now = new AtomicLong(1_000L);
        RunBudget budget = new RunBudget(2, 3, 2, 500, 10_000L);
        BudgetGovernor governor = new BudgetGovernor(budget, now::get);

        // Step budget
        assertTrue(governor.checkBeforeReasoningStep().isAllowed());
        governor.recordReasoningStep();
        assertTrue(governor.checkBeforeReasoningStep().isAllowed());
        governor.recordReasoningStep();
        BudgetGovernor.CheckResult stepExceeded = governor.checkBeforeReasoningStep();
        assertFalse(stepExceeded.isAllowed());
        BudgetGovernor.CheckResult.Exceeded stepEx = (BudgetGovernor.CheckResult.Exceeded) stepExceeded;
        assertEquals(BudgetGovernor.LimitKind.MAX_REASONING_STEPS, stepEx.kind());
        assertEquals(AgentError.Kind.BUDGET_EXCEEDED, stepEx.toAgentError().kind());

        // Tool calls budget
        assertTrue(governor.checkBeforeToolCalls(2).isAllowed());
        governor.recordToolCalls(2);
        assertTrue(governor.checkBeforeToolCalls(1).isAllowed());
        BudgetGovernor.CheckResult toolExceeded = governor.checkBeforeToolCalls(2);
        assertFalse(toolExceeded.isAllowed());
        assertEquals(
                BudgetGovernor.LimitKind.MAX_TOOL_CALLS,
                ((BudgetGovernor.CheckResult.Exceeded) toolExceeded).kind());

        // Handoff depth budget
        assertTrue(governor.checkBeforeHandoff().isAllowed());
        governor.recordHandoff();
        governor.recordHandoff();
        BudgetGovernor.CheckResult handoffExceeded = governor.checkBeforeHandoff();
        assertFalse(handoffExceeded.isAllowed());
        assertEquals(
                BudgetGovernor.LimitKind.MAX_HANDOFF_DEPTH,
                ((BudgetGovernor.CheckResult.Exceeded) handoffExceeded).kind());

        // Cumulative inputTokens + cacheRead + reasoningTokens tracking
        BudgetGovernor tokenGov = new BudgetGovernor(new RunBudget(12, 24, 4, 500, 10_000L), now::get);
        tokenGov.recordUsage(new AgentUsage(300, 50, 350, 40, 120, 10));
        assertTrue(tokenGov.checkBeforeReasoningStep().isAllowed());
        tokenGov.recordUsage(new AgentUsage(220, 30, 250, 20, 80, 0));
        assertEquals(520, tokenGov.totalUsage().inputTokens());
        assertEquals(200, tokenGov.totalUsage().cacheReadInputTokens());
        assertEquals(60, tokenGov.totalUsage().reasoningTokens());
        BudgetGovernor.CheckResult tokenExceeded = tokenGov.checkBeforeReasoningStep();
        assertFalse(tokenExceeded.isAllowed());
        assertEquals(
                BudgetGovernor.LimitKind.MAX_INPUT_TOKENS,
                ((BudgetGovernor.CheckResult.Exceeded) tokenExceeded).kind());

        // Wall-clock timeout budget
        BudgetGovernor wallGov = new BudgetGovernor(new RunBudget(12, 24, 4, 64_000, 5_000L), now::get);
        assertTrue(wallGov.checkBeforeReasoningStep().isAllowed());
        now.addAndGet(5_000L);
        BudgetGovernor.CheckResult wallExceeded = wallGov.checkBeforeReasoningStep();
        assertFalse(wallExceeded.isAllowed());
        assertEquals(
                BudgetGovernor.LimitKind.MAX_WALL_TIME,
                ((BudgetGovernor.CheckResult.Exceeded) wallExceeded).kind());
    }

    @Test
    public void loopDetectorWarnsOnThirdRepeatAndTripsBreakerOnFourthWithCanonicalArgs() {
        // 键顺序不同但语义等价的 JSON 必须生成相同规范化摘要
        String hash1 = LoopDetector.canonicalArgsHash("{\"b\":2,\"a\":{\"y\":9,\"x\":1}}");
        String hash2 = LoopDetector.canonicalArgsHash("{ \"a\" : { \"x\": 1, \"y\": 9 }, \"b\" : 2 }");
        assertEquals(hash1, hash2);

        LoopDetector detector = new LoopDetector();
        assertEquals(LoopDetector.Action.OK,
                detector.recordToolCall("search_docs", "{\"b\":2,\"a\":1}").action());
        assertEquals(LoopDetector.Action.OK,
                detector.recordToolCall("search_docs", "{\"a\":1,\"b\":2}").action());

        LoopDetector.DetectionResult third = detector.recordToolCall("search_docs", "{\"a\":1, \"b\":2}");
        assertEquals(LoopDetector.Action.WARN_AND_CORRECT, third.action());
        assertNotNull(third.correctionPrompt());
        assertTrue(third.correctionPrompt().contains("search_docs"));

        LoopDetector.DetectionResult fourth = detector.recordToolCall("search_docs", "{\"b\":2,\"a\":1}");
        assertEquals(LoopDetector.Action.TRIP_BREAKER, fourth.action());
        assertNull(fourth.correctionPrompt());

        // 不同参数或不同工具应重置连续计数
        assertEquals(LoopDetector.Action.OK,
                detector.recordToolCall("search_docs", "{\"a\":99}").action());
        assertEquals(1, detector.consecutiveSameCallCount());

        // 连续 SCHEMA_VALIDATION_ERROR：第 3 次警告，第 4 次熔断，中间成功则归零
        assertEquals(LoopDetector.Action.OK,
                detector.recordToolOutcome("create_note", ToolInvocationState.SCHEMA_ERROR, "SCHEMA_VALIDATION_ERROR").action());
        assertEquals(LoopDetector.Action.OK,
                detector.recordToolOutcome("create_note", ToolInvocationState.SCHEMA_ERROR, "SCHEMA_VALIDATION_ERROR").action());
        LoopDetector.DetectionResult schemaThird =
                detector.recordToolOutcome("create_note", ToolInvocationState.SCHEMA_ERROR, "SCHEMA_VALIDATION_ERROR");
        assertEquals(LoopDetector.Action.WARN_AND_CORRECT, schemaThird.action());
        assertNotNull(schemaThird.correctionPrompt());

        LoopDetector.DetectionResult schemaFourth =
                detector.recordToolOutcome("create_note", ToolInvocationState.SCHEMA_ERROR, "SCHEMA_VALIDATION_ERROR");
        assertEquals(LoopDetector.Action.TRIP_BREAKER, schemaFourth.action());

        // 成功后清零
        assertEquals(LoopDetector.Action.OK,
                detector.recordToolOutcome("create_note", ToolInvocationState.SUCCEEDED, null).action());
        assertEquals(0, detector.consecutiveSchemaErrorCount());
    }
}
