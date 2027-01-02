package com.yovo.biz_agent.internal.kernel.realtime;

import com.yovo.biz_agent.internal.kernel.cognition.WorkingBeliefState;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.model.cognition.SlowBrainTaskStatus;
import com.yovo.biz_agent.model.cognition.WorkingBeliefSnapshot;
import com.yovo.biz_agent.model.media.MediaModality;
import com.yovo.biz_agent.model.session.ActiveToolExecution;
import com.yovo.biz_agent.model.session.AgentTurnState;
import com.yovo.biz_agent.model.session.MediaTransferState;
import com.yovo.biz_agent.model.session.SessionActivitySnapshot;
import com.yovo.biz_agent.model.session.TurnActivityStage;
import com.yovo.biz_agent.model.tool.PendingApproval;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolInvocationState;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.util.List;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * 验证实时内核协作者拆分后的关键不变量：
 * <ul>
 *   <li>{@link ActiveResponseLedger} 回合+时间围栏绝不误杀新回合 Server-VAD 响应；</li>
 *   <li>{@link TurnEngine} 在工具执行与 HITL 审批期间挂起生成看门狗并准确构建强类型 {@link SessionActivitySnapshot}；</li>
 *   <li>{@link AmbientObservationController} 有界 LRU 抑制表防止长会话内存泄漏与单点配额扣减；</li>
 *   <li>{@link WorkingBeliefState} 强类型 {@link SlowBrainTaskStatus} 进度更新与变更通知。</li>
 * </ul>
 */
public final class TypedActivityAndDualBrainTest {

    private ScheduledExecutorService timer;

    @Before
    public void setUp() {
        timer = Executors.newSingleThreadScheduledExecutor();
    }

    @After
    public void tearDown() {
        timer.shutdownNow();
    }

    @Test
    public void activeResponseLedgerFenceDiscardsLateOrphanButNeverKillsNewTurn() {
        ActiveResponseLedger ledger = new ActiveResponseLedger();
        long now = 10_000L;

        // 1. 看门狗超时为 turnSeq=3 建立围栏
        ledger.armExpirationFence(now, 3L);
        assertTrue(ledger.isSuppressedOrSilenced());

        // 2. 3 秒后迟到响应命中同一 turnSeq 且当前无活跃回合 -> 精确丢弃并自动消耗围栏
        assertTrue(ledger.consumeMatchingExpirationFence(now + 3_000L, 3L, true));
        // 消耗后再次到达不会再误杀
        assertFalse(ledger.consumeMatchingExpirationFence(now + 3_500L, 3L, true));

        // 3. 若用户开启新回合（clearExpirationFence 或 turnSeq 递增），围栏立即失效，绝不误杀正常响应
        ledger.armExpirationFence(now + 5_000L, 4L);
        assertFalse(ledger.consumeMatchingExpirationFence(now + 6_000L, 5L, true));

        // 4. 超过 15s 窗口后自动失效
        ledger.armExpirationFence(now + 10_000L, 6L);
        assertFalse(ledger.consumeMatchingExpirationFence(now + 30_000L, 6L, true));
    }

    @Test
    public void turnEngineSuspendsGenerationWatchdogDuringToolsAndProjectsTypedActivity() throws Exception {
        TurnEngine engine = new TurnEngine(AgentLogger.SILENT, Runnable::run, timer);
        engine.setWatchdogTimeoutsForTest(60L, 60L, 60L);

        AtomicBoolean timedOut = new AtomicBoolean(false);
        engine.onGenerating("response_created", "resp_1", TurnActivityStage.THINKING_FAST);
        engine.armGenerationWatchdog(() -> timedOut.set(true));

        // 进入工具执行并挂起生成看门狗
        engine.suspendWatchdogsForTools();
        engine.onGenerating("tool_call_started", "take_photo", TurnActivityStage.EXECUTING_TOOL);

        ToolSpec photoSpec = new ToolSpec(
                "take_photo",
                "Capture image",
                ToolSpec.EMPTY_OBJECT_SCHEMA,
                ToolCategory.MEDIA_PERCEPTION,
                ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.READ_ONLY_LOCAL,
                ToolOrigin.HOST_ENDPOINT,
                ToolRiskTier.TIER_0_READ_ONLY,
                5_000L,
                Set.of());
        RealtimeToolBridge bridge = new RealtimeToolBridge();
        bridge.onToolStarted("call_1", "take_photo", photoSpec, 1_000L);

        Thread.sleep(120L);
        assertFalse("Generation watchdog must stay suspended during tool execution", timedOut.get());
        assertEquals(AgentTurnState.THINKING, engine.turnState());

        // 强类型工具快照透传 ToolCategory.MEDIA_PERCEPTION
        List<ActiveToolExecution> activeTools = bridge.snapshotTools(null);
        SessionActivitySnapshot activity = engine.buildActivitySnapshot(activeTools, null, false);
        assertEquals(TurnActivityStage.EXECUTING_TOOL, activity.stage());
        assertNotNull(activity.primaryTool());
        assertEquals(ToolCategory.MEDIA_PERCEPTION, activity.primaryTool().category());
        assertEquals("take_photo", activity.primaryToolName());

        // 命中 HITL 审批时阶段切为 AWAITING_APPROVAL 且工具状态切为 AWAITING_HUMAN
        PendingApproval approval = new PendingApproval(
                "apr_1", "run_1", "sess_1", "agent.yobot", "call_1",
                "take_photo", "{}", ToolRiskTier.TIER_2_CONSEQUENTIAL_HITL, 1_100L);
        SessionActivitySnapshot approvalSnap = engine.buildActivitySnapshot(
                bridge.snapshotTools(approval), approval, false);
        assertEquals(TurnActivityStage.AWAITING_APPROVAL, approvalSnap.stage());
        assertEquals(ToolInvocationState.AWAITING_HUMAN, approvalSnap.primaryTool().state());

        // 媒体上行状态映射
        bridge.onToolFinished("call_1");
        engine.onTurnSettled("done", "");
        engine.updateMediaTransfer(new MediaTransferState(
                MediaTransferState.Phase.UPLOADING, MediaModality.IMAGE, "endpoint_cam", 28_000, 1_200L));
        SessionActivitySnapshot uploadSnap = engine.buildActivitySnapshot(List.of(), null, false);
        assertEquals(TurnActivityStage.UPLOADING_MEDIA, uploadSnap.stage());
        assertEquals(28_000, uploadSnap.mediaTransfer().payloadBytes());
    }

    @Test
    public void ambientObservationControllerBoundsSuppressedItemsAndDebitsOncePerTurn() {
        AmbientObservationController controller = new AmbientObservationController();
        for (int i = 0; i < 320; i++) {
            controller.markSuppressedLocally("item_" + i);
        }
        assertFalse("Oldest suppressed item must be evicted by LRU bound",
                controller.isSuppressedLocally("item_0"));
        assertTrue("Most recent suppressed item must be retained",
                controller.isSuppressedLocally("item_319"));

        assertTrue(controller.tryDebitProactiveBudgetForTurn());
        assertFalse("Second debit in same turn must be rejected",
                controller.tryDebitProactiveBudgetForTurn());
        controller.settleTurn();
        assertTrue("New turn may debit again", controller.tryDebitProactiveBudgetForTurn());
    }

    @Test
    public void workingBeliefStateTracksTypedSlowBrainStatusAndNotifiesListener() {
        WorkingBeliefState belief = new WorkingBeliefState();
        AtomicInteger notifications = new AtomicInteger();
        belief.setChangeListener(notifications::incrementAndGet);

        belief.upsertTask("s2_1", "sess_1", "Compare hotel prices",
                SlowBrainTaskStatus.RETRIEVING_MEMORY, null, "Retrieving memory", 0);
        belief.upsertTask("s2_1", "sess_1", "Compare hotel prices",
                SlowBrainTaskStatus.EXECUTING_TOOL, "memory_search", "Searching preferences", 1);
        belief.addInsight("s2_1", "reasoner", "Option A is best value", 6);

        WorkingBeliefSnapshot snap = belief.snapshot();
        assertTrue(snap.hasActiveTasks());
        assertEquals(SlowBrainTaskStatus.EXECUTING_TOOL, snap.runningTasks().get(0).status());
        assertEquals("memory_search", snap.runningTasks().get(0).activeToolName());
        assertEquals(1, snap.runningTasks().get(0).stepCount());
        assertEquals(3, notifications.get());

        belief.consumeInsight("s2_1");
        assertTrue(belief.snapshot().pendingInsights().isEmpty());
        assertEquals(4, notifications.get());
    }
}
