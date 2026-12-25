package com.yovo.biz_agent.internal.kernel.background;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.agents.lingmou.LingmouAgentPlugin;
import com.yovo.biz_agent.internal.kernel.context.ContextAssembler;
import com.yovo.biz_agent.internal.kernel.context.DefaultSkillRegistry;
import com.yovo.biz_agent.internal.kernel.memory.DefaultMemoryService;
import com.yovo.biz_agent.internal.kernel.memory.DocumentVaultMemoryEngine;
import com.yovo.biz_agent.internal.kernel.runtime.DefaultResourceRegistry;
import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.MemoryService;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.background.BackgroundTask;
import com.yovo.biz_agent.model.background.RoutineSpec;
import com.yovo.biz_agent.model.memory.CoreMemoryBlock;
import com.yovo.biz_agent.model.wakeup.WakeupMode;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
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

            String taskId = runner.submitTask("sess_1", LingmouAgentPlugin.AGENT_ID,
                    "Summarize daily notes", 6, () -> "3 action items found");
            assertEquals(BackgroundTask.Status.COMPLETED, completed.get().status());
            assertEquals("3 action items found", completed.get().resultSummary());
            assertEquals(1, runner.listTasks().size());
            assertEquals(taskId, runner.listTasks().get(0).taskId());

            runner.registerRoutine(new RoutineSpec(
                    "routine_daily", LingmouAgentPlugin.AGENT_ID, "Daily Digest",
                    60_000L, "{\"type\":\"digest\"}", 5, true));
            runner.triggerHeartbeatNow();
            assertEquals(1, routineHits.get());
            runner.shutdown();
        } finally {
            timer.shutdownNow();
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

        // 验证灵眸插件 SDK 默认品牌为「灵眸」且支持三种正交唤醒模式，同时宿主覆写为 GGEC Bot 生效
        LingmouAgentPlugin lingmou = new LingmouAgentPlugin();
        assertEquals(LingmouAgentPlugin.SDK_BRAND_NAME, lingmou.spec().descriptor().displayName());
        assertTrue(lingmou.spec().defaultWakeupPolicy().supports(WakeupMode.EXPLICIT_SESSION));
        assertTrue(lingmou.spec().defaultWakeupPolicy().supports(WakeupMode.HYBRID_VAD_WAKEUP));
        assertTrue(lingmou.spec().defaultWakeupPolicy().supports(WakeupMode.PROACTIVE_AMBIENT));

        ContextAssembler assembler = new ContextAssembler(
                memory, new DefaultResourceRegistry(), new DefaultSkillRegistry(),
                HostPersonaOverride.named("GGEC Bot"));
        ContextAssembler.AssembledContext assembled = assembler.assemble(
                lingmou.spec(), Set.of(), 8_000, null, null, List.of(), Map.of());
        assertTrue(assembled.systemPrompt().contains("GGEC Bot"));
        assertTrue(assembled.systemPrompt().contains("Prefers concise Chinese replies"));
    }
}
