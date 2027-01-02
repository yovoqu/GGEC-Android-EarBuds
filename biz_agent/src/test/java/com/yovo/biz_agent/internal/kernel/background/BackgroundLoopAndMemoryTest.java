package com.yovo.biz_agent.internal.kernel.background;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.agents.yobot.YoBotAgentPlugin;
import com.yovo.biz_agent.internal.kernel.context.ContextAssembler;
import com.yovo.biz_agent.internal.kernel.memory.DefaultMemoryService;
import com.yovo.biz_agent.internal.kernel.memory.DocumentVaultMemoryEngine;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultResourceRegistry;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.ContextPort;
import com.yovo.biz_agent.internal.port.MemoryService;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.background.BackgroundTask;
import com.yovo.biz_agent.model.background.RoutineSpec;
import com.yovo.biz_agent.model.context.AssembledPrompt;
import com.yovo.biz_agent.model.memory.CoreMemoryBlock;
import com.yovo.biz_agent.model.wakeup.WakeupMode;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

public final class BackgroundLoopAndMemoryTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void backgroundLoop_executesTaskAndTriggersHeartbeatRoutine() {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor();
        AtomicReference<BackgroundTask> completed = new AtomicReference<>();
        AtomicInteger routineHits = new AtomicInteger();
        try {
            BackgroundLoopRunner runner = new BackgroundLoopRunner(
                    System::currentTimeMillis,
                    AgentLogger.SILENT,
                    Runnable::run,
                    timer,
                    new BackgroundLoopRunner.Listener() {
                        @Override
                        public void onTaskCompleted(@NonNull BackgroundTask task, int urgency) {
                            completed.set(task);
                        }

                        @Override
                        public void onRoutineTriggered(@NonNull RoutineSpec routine) {
                            routineHits.incrementAndGet();
                        }
                    });

            String taskId = runner.submitTask("sess_1", YoBotAgentPlugin.AGENT_ID,
                    "Summarize daily notes", 6, () -> "3 action items found");
            assertEquals(BackgroundTask.Status.COMPLETED, completed.get().status());
            assertEquals("3 action items found", completed.get().resultSummary());
            assertEquals(1, runner.listTasks().size());
            assertEquals(taskId, runner.listTasks().get(0).taskId());

            runner.registerRoutine(new RoutineSpec(
                    "routine_daily", YoBotAgentPlugin.AGENT_ID, "Daily Digest",
                    60_000L, "{\"type\":\"digest\"}", 5, true));
            runner.triggerHeartbeatNow();
            assertEquals(1, routineHits.get());
            runner.shutdown();
        } finally {
            timer.shutdownNow();
        }
    }

    @Test
    public void routineRunsOnBackgroundExecutorWithHeartbeatAndCronSemantics() throws Exception {
        ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> new Thread(r, "timer-thread"));
        ExecutorService bgPool = Executors.newSingleThreadExecutor(r -> new Thread(r, "bg-worker"));
        AtomicReference<String> executionThread = new AtomicReference<>();
        AtomicReference<BackgroundLoopRunner.RoutineExecutionMetadata> capturedMeta = new AtomicReference<>();
        AtomicInteger triggerCount = new AtomicInteger(0);
        AtomicBoolean busy = new AtomicBoolean(true);
        CountDownLatch cronFired = new CountDownLatch(1);
        try {
            BackgroundLoopRunner runner = new BackgroundLoopRunner(
                    System::currentTimeMillis,
                    AgentLogger.SILENT,
                    bgPool,
                    timer,
                    new BackgroundLoopRunner.Listener() {
                        @Override
                        public void onTaskCompleted(@NonNull BackgroundTask task, int urgency) {
                        }

                        @Override
                        public void onRoutineTriggered(@NonNull RoutineSpec routine) {
                        }

                        @Override
                        public void onRoutineTriggered(
                                @NonNull RoutineSpec routine,
                                @NonNull BackgroundLoopRunner.RoutineExecutionMetadata metadata) {
                            executionThread.set(Thread.currentThread().getName());
                            capturedMeta.set(metadata);
                            triggerCount.incrementAndGet();
                            if (metadata.kind() == BackgroundLoopRunner.RoutineKind.CRON) {
                                cronFired.countDown();
                            }
                        }
                    });
            runner.setSkipWhenBusyPredicate(busy::get);

            assertTrue(BackgroundLoopRunner.isHeartbeatOk("HEARTBEAT_OK"));
            assertTrue(BackgroundLoopRunner.isHeartbeatOk("  heartbeat_ok  "));
            assertTrue(!BackgroundLoopRunner.isHeartbeatOk("Disk space critical"));

            runner.registerHeartbeat(new RoutineSpec(
                    "hb_1", YoBotAgentPlugin.AGENT_ID, "Health", 60_000L, "{}", 2, true));
            runner.triggerHeartbeatNow();
            // 忙时 Heartbeat 被跳过
            Thread.sleep(50L);
            assertEquals(0, triggerCount.get());

            // 注册 Cron 例程：即使忙也按隔离执行元数据在 backgroundExecutor 上运行
            runner.registerCron(new RoutineSpec(
                    "cron_1", YoBotAgentPlugin.AGENT_ID, "Report", 60_000L, "{}", 4, true));
            runner.triggerHeartbeatNow();
            assertTrue(cronFired.await(2, TimeUnit.SECONDS));
            assertEquals("bg-worker", executionThread.get());
            assertEquals(BackgroundLoopRunner.RoutineKind.CRON, capturedMeta.get().kind());
            assertTrue(capturedMeta.get().isolatedSessionId().startsWith("cron:cron_1:"));
            runner.shutdown();
        } finally {
            timer.shutdownNow();
            bgPool.shutdownNow();
        }
    }

    @Test
    public void coreMemoryAppendAndHostPersonaOverride_workEndToEnd() throws Exception {
        DocumentVaultMemoryEngine vault = new DocumentVaultMemoryEngine(
                tempFolder.newFolder("vault"), System::currentTimeMillis, AgentLogger.SILENT);
        DefaultMemoryService memory = new DefaultMemoryService(vault, System::currentTimeMillis, true);

        memory.appendCoreBlock(MemoryService.CORE_KEY_USER, "Prefers concise Chinese replies", 1_600);
        memory.appendCoreBlock(MemoryService.CORE_KEY_USER, "Secret sk-1234567890abcdef should redact", 1_600);

        List<CoreMemoryBlock> blocks = memory.listCoreBlocks();
        assertEquals(1, blocks.size());
        assertEquals(MemoryService.CORE_KEY_USER, blocks.get(0).key());
        assertTrue(blocks.get(0).content().contains("Prefers concise Chinese replies"));
        assertTrue(!blocks.get(0).content().contains("sk-1234567890abcdef"));

        // 验证 YoBot Personal Agent 默认品牌为「YoBot」且支持三种正交唤醒模式，同时宿主覆写为 Assistant 生效
        YoBotAgentPlugin yobot = new YoBotAgentPlugin();
        assertEquals(YoBotAgentPlugin.SDK_BRAND_NAME, yobot.spec().descriptor().displayName());
        assertTrue(yobot.spec().defaultWakeupPolicy().supports(WakeupMode.EXPLICIT_SESSION));
        assertTrue(yobot.spec().defaultWakeupPolicy().supports(WakeupMode.HYBRID_VAD_WAKEUP));
        assertTrue(yobot.spec().defaultWakeupPolicy().supports(WakeupMode.PROACTIVE_AMBIENT));

        ContextAssembler assembler = ContextAssembler.builder(memory, new DefaultResourceRegistry())
                .hostPersona(HostPersonaOverride.named("Assistant"))
                .build();
        AssembledPrompt assembled = assembler.assemble(new ContextPort.AssemblyRequest(
                yobot.spec(),
                HostPersonaOverride.named("Assistant"),
                "sess_bg_test",
                List.of(),
                List.of(),
                null,
                null,
                null,
                null,
                null,
                ContextPort.ChannelType.TEXT,
                8_000,
                1_024));
        String systemPrompt = assembled.flatSystemPrompt();
        assertTrue(systemPrompt.contains("Assistant"));
        assertTrue(systemPrompt.contains("Prefers concise Chinese replies"));
    }
}
