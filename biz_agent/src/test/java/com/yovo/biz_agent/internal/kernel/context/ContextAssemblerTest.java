package com.yovo.biz_agent.internal.kernel.context;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.yovo.biz_agent.api.AgentSubscription;
import com.yovo.biz_agent.internal.port.ContextPort;
import com.yovo.biz_agent.internal.port.MemoryService;
import com.yovo.biz_agent.internal.port.ModelGatewayPort;
import com.yovo.biz_agent.internal.port.ResourceRegistry;
import com.yovo.biz_agent.internal.port.SkillPort;
import com.yovo.biz_agent.internal.port.TokenCounterPort;
import com.yovo.biz_agent.model.agent.AgentArchetype;
import com.yovo.biz_agent.model.agent.AgentDescriptor;
import com.yovo.biz_agent.model.agent.HostPersonaOverride;
import com.yovo.biz_agent.model.agent.Modality;
import com.yovo.biz_agent.model.cognition.SlowBrainTaskStatus;
import com.yovo.biz_agent.model.cognition.WorkingBeliefSnapshot;
import com.yovo.biz_agent.model.context.AssembledPrompt;
import com.yovo.biz_agent.model.context.CompactionCheckpoint;
import com.yovo.biz_agent.model.context.ContextBudgetReport;
import com.yovo.biz_agent.model.context.PromptBlock;
import com.yovo.biz_agent.model.context.PromptZone;
import com.yovo.biz_agent.model.memory.CoreMemoryBlock;
import com.yovo.biz_agent.model.memory.MemoryBackendMode;
import com.yovo.biz_agent.model.memory.MemoryCategory;
import com.yovo.biz_agent.model.memory.MemoryEpisode;
import com.yovo.biz_agent.model.memory.MemoryFact;
import com.yovo.biz_agent.model.memory.MemoryHit;
import com.yovo.biz_agent.model.memory.MemoryPolicy;
import com.yovo.biz_agent.model.memory.MemoryQuery;
import com.yovo.biz_agent.model.memory.MemoryScope;
import com.yovo.biz_agent.model.model.ModelCapability;
import com.yovo.biz_agent.model.model.ModelCapabilitySlot;
import com.yovo.biz_agent.model.model.ModelDescriptor;
import com.yovo.biz_agent.model.model.ModelRef;
import com.yovo.biz_agent.model.model.ModelRequirement;
import com.yovo.biz_agent.model.model.ModelRole;
import com.yovo.biz_agent.model.model.ModelTier;
import com.yovo.biz_agent.model.model.ModelTransportKind;
import com.yovo.biz_agent.model.model.ResolvedModelEndpoint;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.ExecutionChannel;
import com.yovo.biz_agent.model.skill.ActivatedSkillPayload;
import com.yovo.biz_agent.model.skill.SkillManifest;
import com.yovo.biz_agent.model.skill.SkillResourcePayload;
import com.yovo.biz_agent.model.skill.SkillSourcePriority;
import com.yovo.biz_agent.model.tool.ResourceDescriptor;
import com.yovo.biz_agent.model.tool.ToolAnnotations;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolOrigin;
import com.yovo.biz_agent.model.tool.ToolPolicy;
import com.yovo.biz_agent.model.tool.ToolRiskTier;
import com.yovo.biz_agent.model.tool.ToolSpec;
import com.yovo.biz_agent.spi.AgentSpec;
import com.yovo.biz_agent.spi.ResourceProvider;

import org.junit.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;

public final class ContextAssemblerTest {

    @Test
    public void fourStatePressureFsmDrivesGreenYellowOrangeAndRedCorrectly() {
        FakeMemoryService memory = new FakeMemoryService();
        memory.coreBlocks.add(new CoreMemoryBlock("USER", "Prefers concise engineering specs", 1_000, 1L));
        FakeSkillPort skillPort = new FakeSkillPort();
        skillPort.available.add(new SkillManifest(
                "code_reviewer", "Review Java code safely", "1.0.0", null, "builtin",
                SkillSourcePriority.BUILTIN_ASSETS, Set.of(), Set.of(), Set.of(), List.of(), "h1"));

        CompactionCheckpointStore cpStore = CompactionCheckpointStore.inMemory();
        AtomicInteger llmCompactorCalls = new AtomicInteger(0);
        ContextAssembler assembler = ContextAssembler.builder(memory, new EmptyResourceRegistry())
                .skillPort(skillPort)
                .hostPersona(HostPersonaOverride.named("YoBot"))
                .cleanerConfig(new ToolResultCleaner.Config(
                        0.65, 2, 400, ToolResultCleaner.Config.DEFAULT_EXCLUDE_TOOLS, 80))
                .checkpointStore(cpStore)
                .llmSummaryInvoker((sessionId, prev, turns, maxChars) -> {
                    llmCompactorCalls.incrementAndGet();
                    return "Goal:\n- Complete Wave 2B\nDecisions:\n- Verified FSM\nOpenTasks:\n- none\nKeyFacts:\n- Compacted " + turns.size() + " msgs\nArtifacts:\n- none";
                })
                .clock(() -> 100_000L)
                .build();

        AgentSpec spec = testAgentSpec("agent.main", "You are the main assistant.", MemoryPolicy.DEFAULT_CONVERSATIONAL);
        ToolSpec toolA = tool("search_web", "Search web documents");

        // 1. HEALTHY_GREEN (<= 65%)
        List<AgentMessage> smallHistory = List.of(
                userMsg("u1", "Hello"),
                assistantTextMsg("a1", "Hi there!"));
        AssembledPrompt green = assembler.assemble(new ContextPort.AssemblyRequest(
                spec, HostPersonaOverride.NONE, "sess_fsm", smallHistory, List.of(toolA),
                null, "Hello", null, "Prefer concise replies.", "time=10:00",
                ContextPort.ChannelType.TEXT, 8_000, 1_000));
        assertEquals(ContextBudgetReport.PressureZone.HEALTHY_GREEN, green.budgetReport().pressureZone());
        assertEquals(0, green.budgetReport().clearedToolResultsCount());
        assertFalse(green.budgetReport().compactedThisTurn());
        assertFalse(green.budgetReport().emergencyTrimmed());
        assertNotNull(green.promptCacheKey());
        assertTrue(green.promptCacheKey().startsWith("pk_"));
        assertFalse(green.promptCacheKey().startsWith("cachedContents/"));
        assertTrue(green.systemBlocks().stream()
                .anyMatch(b -> b.zone() == PromptZone.ZONE_A_STATIC && b.text().contains("<available_skills>")));
        assertTrue(green.systemBlocks().stream()
                .anyMatch(b -> b.zone() == PromptZone.ZONE_B_SESSION_WARM
                        && PromptComposer.BLOCK_ZONE_B_USER_RULES.equals(b.blockId())
                        && b.text().contains("Prefer concise replies.")));

        // 缓存路由键在 Zone C 变动时保持稳定
        AssembledPrompt greenTurn2 = assembler.assemble(new ContextPort.AssemblyRequest(
                spec, HostPersonaOverride.NONE, "sess_fsm", smallHistory, List.of(toolA),
                null, "Hello", "Task running", "Prefer concise replies.", "time=10:01",
                ContextPort.ChannelType.TEXT, 8_000, 1_000));
        assertEquals(green.promptCacheKey(), greenTurn2.promptCacheKey());

        // 2. CLEARED_YELLOW (65% < ratio <= 80%): 触发 ToolResultCleaner，绝不触发 Compaction
        List<AgentMessage> yellowHistory = new ArrayList<>();
        yellowHistory.add(userMsg("yu1", "Dump logs"));
        yellowHistory.add(assistantCallMsg("ya1", "c1", "fetch_logs"));
        yellowHistory.add(toolMsg("yt1", "c1", "fetch_logs",
                "{\"artifact\":\"artifact://file/s/r/1.log\",\"body\":\"" + "A".repeat(4_800) + "\"}"));
        yellowHistory.add(assistantTextMsg("ya1_f", "Analyzed logs."));
        yellowHistory.add(userMsg("yu2", "Check status 2"));
        yellowHistory.add(assistantCallMsg("ya2", "c2", "check_status"));
        yellowHistory.add(toolMsg("yt2", "c2", "check_status", "{\"ok\":true}"));
        yellowHistory.add(assistantTextMsg("ya2_f", "OK 2"));
        yellowHistory.add(userMsg("yu3", "Check status 3"));
        yellowHistory.add(assistantCallMsg("ya3", "c3", "check_status"));
        yellowHistory.add(toolMsg("yt3", "c3", "check_status", "{\"ok\":true}"));
        yellowHistory.add(assistantTextMsg("ya3_f", "OK 3"));

        // targetBudget = 2400 - 400 = 2000; 初始约 ~1450 tokens (~72% -> Yellow)
        AssembledPrompt yellow = assembler.assemble(new ContextPort.AssemblyRequest(
                spec, HostPersonaOverride.NONE, "sess_yellow", yellowHistory, List.of(toolA),
                null, "Check status 3", null, null, null,
                ContextPort.ChannelType.TEXT, 2_400, 400));
        assertEquals(ContextBudgetReport.PressureZone.CLEARED_YELLOW, yellow.budgetReport().pressureZone());
        assertEquals(1, yellow.budgetReport().clearedToolResultsCount());
        assertNotNull(yellow.activeCheckpoint());
        assertEquals("yt1", yellow.activeCheckpoint().clearingAnchorMessageId());
        assertFalse(yellow.budgetReport().compactedThisTurn());
        assertEquals(0, llmCompactorCalls.get());

        // 3. COMPACTED_ORANGE (> 80%): 触发增量压缩并持久化 CompactionCheckpoint 至 Zone B 末尾
        List<AgentMessage> orangeHistory = new ArrayList<>();
        for (int i = 1; i <= 8; i++) {
            orangeHistory.add(userMsg("ou" + i, "Detailed requirement round " + i + ": " + "R".repeat(520)));
            orangeHistory.add(assistantTextMsg("oa" + i, "Detailed answer round " + i + ": " + "D".repeat(520)));
        }
        AssembledPrompt orange = assembler.assemble(new ContextPort.AssemblyRequest(
                spec, HostPersonaOverride.NONE, "sess_orange", orangeHistory, List.of(toolA),
                null, "Latest", null, null, null,
                ContextPort.ChannelType.TEXT, 2_800, 400));
        assertEquals(ContextBudgetReport.PressureZone.COMPACTED_ORANGE, orange.budgetReport().pressureZone());
        assertTrue(orange.budgetReport().compactedThisTurn());
        assertTrue(orange.budgetReport().usedLlmCompactor());
        assertNotNull(orange.activeCheckpoint());
        assertEquals(orange.activeCheckpoint(), assembler.getCheckpoint("sess_orange"));
        assertTrue(orange.messages().size() < orangeHistory.size());
        assertTrue(orange.systemBlocks().stream().anyMatch(
                b -> b.zone() == PromptZone.ZONE_B_SESSION_WARM
                        && PromptComposer.BLOCK_ZONE_B_COMPACTION_CHECKPOINT.equals(b.blockId())
                        && b.cacheBreakpoint()));

        // 后续绿区回合复用同一检查点，不再次调用 LLM 压缩
        int callsAfterOrange = llmCompactorCalls.get();
        List<AgentMessage> nextTurnHistory = new ArrayList<>(orangeHistory);
        nextTurnHistory.add(userMsg("ou9", "Quick confirmation?"));
        AssembledPrompt reused = assembler.assemble(new ContextPort.AssemblyRequest(
                spec, HostPersonaOverride.NONE, "sess_orange", nextTurnHistory, List.of(toolA),
                null, "Quick confirmation?", null, null, null,
                ContextPort.ChannelType.TEXT, 6_000, 400));
        assertEquals(ContextBudgetReport.PressureZone.HEALTHY_GREEN, reused.budgetReport().pressureZone());
        assertFalse(reused.budgetReport().compactedThisTurn());
        assertEquals(orange.activeCheckpoint(), reused.activeCheckpoint());
        assertEquals(callsAfterOrange, llmCompactorCalls.get());

        // 4. EMERGENCY_RED (> 85% 即使单组压缩卸载工具输出后仍超红线): 安全按原子组/成对工具单元裁剪
        List<AgentMessage> redHistory = new ArrayList<>();
        redHistory.add(userMsg("ru1", "Single mega turn " + "M".repeat(600)));
        redHistory.add(assistantCallMsg("ra1", "rc1", "heavy_tool", "{\"payload\":\"" + "X".repeat(2_000) + "\"}"));
        redHistory.add(toolMsg("rt1", "rc1", "heavy_tool", "{\"data\":\"" + "X".repeat(3_500) + "\"}"));
        redHistory.add(assistantCallMsg("ra2", "rc2", "heavy_tool", "{\"payload\":\"" + "Y".repeat(2_000) + "\"}"));
        redHistory.add(toolMsg("rt2", "rc2", "heavy_tool", "{\"data\":\"" + "Y".repeat(3_500) + "\"}"));
        redHistory.add(assistantTextMsg("ra_final", "Final synthesis. " + "S".repeat(400)));

        // 使用极高 clearAtLeastTokens 禁用清理，先经单组大工具输出卸载仍超 85%，再触发红区成对工具单元硬裁剪
        ContextAssembler redAssembler = ContextAssembler.builder(memory, new EmptyResourceRegistry())
                .cleanerConfig(new ToolResultCleaner.Config(
                        0.65, 10, 999_999, ToolResultCleaner.Config.DEFAULT_EXCLUDE_TOOLS, 80))
                .build();
        AssembledPrompt red = redAssembler.assemble(new ContextPort.AssemblyRequest(
                spec, HostPersonaOverride.NONE, "sess_red", redHistory, List.of(toolA),
                null, "Single mega turn", null, null, null,
                ContextPort.ChannelType.TEXT, 1_400, 200));
        assertEquals(ContextBudgetReport.PressureZone.EMERGENCY_RED, red.budgetReport().pressureZone());
        assertTrue(red.budgetReport().compactedThisTurn());
        assertTrue(red.budgetReport().emergencyTrimmed());
        assertTrue("Red emergency trim must never break tool pairing",
                AtomicTurnGroup.hasValidToolPairing(red.messages()));

        assembler.clearSession("sess_orange");
        assertNull(assembler.getCheckpoint("sess_orange"));
    }

    @Test
    public void calibratedTokenMeterEmaClampsAndHandlesMultimodalAndOptionalPort() throws Exception {
        AtomicInteger portCalls = new AtomicInteger(0);
        TokenCounterPort exactPort = (endpoint, request) -> {
            portCalls.incrementAndGet();
            return CompletableFuture.completedFuture(4_321);
        };
        CalibratedTokenMeter meter = new CalibratedTokenMeter(exactPort);

        // 1. 中英字符差异基础估算：相同字符数下中文估算显著高于英文
        int englishTokens = meter.estimateText("a".repeat(100));
        int chineseTokens = meter.estimateText("中".repeat(100));
        assertTrue("CJK should estimate significantly more tokens than ASCII for equal char length",
                chineseTokens > englishTokens * 2);

        // 2. 多模态固定成本：Image 默认 765 tokens，Audio 按字节/时长估算
        assertEquals(765, meter.estimatePart(new ContentPart.Image(new byte[]{1, 2, 3}, "image/png", 1L)));
        assertEquals(320, meter.estimateAudioDurationMs(10_000L));
        assertEquals(32, meter.estimateAudioBytes(32_000L));

        // 3. EMA 校准向真实比例收敛，且极端异常值被严格夹逼在 [0.5, 2.0]
        for (int i = 0; i < 30; i++) {
            int est = meter.estimateText("test calibration sample sentence");
            // 真实用量持续是估算的 5x -> 必须被夹逼在 MAX_CALIBRATION_FACTOR (2.0)
            meter.recordActualUsage(est, new AgentUsage(est * 5, 10, est * 5 + 10, 0));
        }
        assertTrue(meter.calibrationFactor() <= CalibratedTokenMeter.MAX_CALIBRATION_FACTOR);
        assertTrue(meter.calibrationFactor() > 1.8);

        for (int i = 0; i < 40; i++) {
            int est = meter.estimateText("test calibration sample sentence");
            // 真实用量持续远小于估算 -> 必须被夹逼在 MIN_CALIBRATION_FACTOR (0.5)
            meter.recordActualUsage(est, new AgentUsage(Math.max(1, est / 10), 10, Math.max(1, est / 10) + 10, 0));
        }
        assertTrue(meter.calibrationFactor() >= CalibratedTokenMeter.MIN_CALIBRATION_FACTOR);
        assertTrue(meter.calibrationFactor() < 0.65);

        // 4. 可选 TokenCounterPort 精确计数与异常降级
        ResolvedModelEndpoint endpoint = new ResolvedModelEndpoint(
                new ModelDescriptor(
                        new ModelRef("anthropic", "claude-test"), "Claude Test", null,
                        ModelTransportKind.HTTP_CHAT, ModelTier.BALANCED,
                        Set.of(ModelCapability.TEXT_STREAM), 128_000, 4_096, true),
                "https://api.example.com", "secret", "anthropic", null);
        ModelGatewayPort.ChatRequest chatReq = new ModelGatewayPort.ChatRequest(
                "System", List.of(userMsg("m1", "Hello")), List.of(), null, 512, false);
        assertEquals(Integer.valueOf(4_321), meter.countTokensAsync(endpoint, chatReq).get());
        assertEquals(1, portCalls.get());

        // 5. Segmented EMA by modelKey + RedactedReasoning accounting
        meter.resetCalibration();
        int redactedCost = meter.estimatePart(new ContentPart.RedactedReasoning("encrypted-thinking-payload-1234567890"));
        assertTrue("RedactedReasoning must contribute positive token cost", redactedCost > 0);

        String modelA = "openai:gpt-4o";
        String modelB = "anthropic:claude-sonnet";
        for (int i = 0; i < 15; i++) {
            meter.recordActualUsage(modelA, 100, new AgentUsage(180, 10, 190, 0));
            meter.recordActualUsage(modelB, 100, new AgentUsage(60, 10, 70, 0));
        }
        assertTrue("modelA EMA must converge upward", meter.calibrationFactor(modelA) > 1.65);
        assertTrue("modelB EMA must converge downward independently", meter.calibrationFactor(modelB) < 0.70);
        assertEquals("Default model key must remain uncorrupted at 1.0", 1.0, meter.calibrationFactor(null), 1e-9);

        CalibratedTokenMeter failingPortMeter = new CalibratedTokenMeter(
                (ep, req) -> CompletableFuture.failedFuture(new RuntimeException("network down")));
        int fallbackTokens = failingPortMeter.countTokensAsync(endpoint, chatReq).get();
        assertEquals(failingPortMeter.estimateChatRequest(chatReq), fallbackTokens);
    }

    @Test
    public void multiTurnGreenToYellowAnchorReplayNeverEagerlyClearsNewOutputsAndVoiceSkipsLiveEmbedding() {
        FakeMemoryService memory = new FakeMemoryService();
        CompactionCheckpointStore cpStore = CompactionCheckpointStore.inMemory();
        ContextAssembler assembler = ContextAssembler.builder(memory, new EmptyResourceRegistry())
                .cleanerConfig(new ToolResultCleaner.Config(
                        0.65, 2, 400, ToolResultCleaner.Config.DEFAULT_EXCLUDE_TOOLS, 80))
                .checkpointStore(cpStore)
                .clock(() -> 50_000L)
                .build();

        AgentSpec spec = testAgentSpec("agent.anchor", "Assistant instructions.", MemoryPolicy.DEFAULT_CONVERSATIONAL);
        ToolSpec toolA = tool("fetch_logs", "Fetch service logs");

        // Turn 1 (YELLOW): t1 cleared and persisted as anchor
        List<AgentMessage> history = new ArrayList<>();
        history.add(userMsg("u1", "Dump logs 1"));
        history.add(assistantCallMsg("a1", "c1", "fetch_logs"));
        history.add(toolMsg("t1", "c1", "fetch_logs", "{\"body\":\"" + "A".repeat(4_800) + "\"}"));
        history.add(assistantTextMsg("a1_f", "Analyzed 1."));
        history.add(userMsg("u2", "Dump logs 2"));
        history.add(assistantCallMsg("a2", "c2", "fetch_logs"));
        history.add(toolMsg("t2", "c2", "fetch_logs", "{\"body\":\"" + "B".repeat(4_800) + "\"}"));
        history.add(assistantTextMsg("a2_f", "Analyzed 2."));
        history.add(userMsg("u3", "Check 3"));
        history.add(assistantCallMsg("a3", "c3", "check_status"));
        history.add(toolMsg("t3", "c3", "check_status", "{\"ok\":true}"));
        history.add(assistantTextMsg("a3_f", "OK 3"));

        // targetBudget = 4000 - 400 = 3600; total ~2600 (~72% -> YELLOW), clears t1, keeps t2/t3
        AssembledPrompt turn1Yellow = assembler.assemble(new ContextPort.AssemblyRequest(
                spec, HostPersonaOverride.NONE, "sess_multi_anchor", history, List.of(toolA),
                null, "Check 3", null, null, null,
                ContextPort.ChannelType.TEXT, 4_000, 400));
        assertEquals(ContextBudgetReport.PressureZone.CLEARED_YELLOW, turn1Yellow.budgetReport().pressureZone());
        assertNotNull(turn1Yellow.activeCheckpoint());
        assertEquals("t1", turn1Yellow.activeCheckpoint().clearingAnchorMessageId());

        // Turn 2 (GREEN with wider budget): add turn 4 so t2 is now outside keepRecent=2,
        // but because Turn 2 is HEALTHY_GREEN, replayAnchoredOnly MUST ONLY replay t1 and NEVER eagerly clear t2!
        history.add(userMsg("u4", "Check 4"));
        history.add(assistantCallMsg("a4", "c4", "check_status"));
        history.add(toolMsg("t4", "c4", "check_status", "{\"ok\":true}"));
        history.add(assistantTextMsg("a4_f", "OK 4"));

        AssembledPrompt turn2Green = assembler.assemble(new ContextPort.AssemblyRequest(
                spec, HostPersonaOverride.NONE, "sess_multi_anchor", history, List.of(toolA),
                null, "Check 4", null, null, null,
                ContextPort.ChannelType.TEXT, 10_000, 400));
        assertEquals(ContextBudgetReport.PressureZone.HEALTHY_GREEN, turn2Green.budgetReport().pressureZone());
        assertEquals("Anchor must not advance during HEALTHY_GREEN turn",
                "t1", turn2Green.activeCheckpoint().clearingAnchorMessageId());
        ContentPart.ToolOutput t1Out = (ContentPart.ToolOutput) turn2Green.messages().stream()
                .filter(m -> "t1".equals(m.id())).findFirst().orElseThrow().parts().get(0);
        ContentPart.ToolOutput t2Out = (ContentPart.ToolOutput) turn2Green.messages().stream()
                .filter(m -> "t2".equals(m.id())).findFirst().orElseThrow().parts().get(0);
        assertTrue("Anchored t1 must stay deterministically cleared", t1Out.resultJson().startsWith("[tool_result cleared;"));
        assertFalse("Newer t2 must NOT be eagerly cleared on a GREEN turn", t2Out.resultJson().startsWith("[tool_result cleared;"));

        // Turn 3 (YELLOW again on tighter budget): now anchor properly advances from t1 -> t2 and persists!
        AssembledPrompt turn3Yellow = assembler.assemble(new ContextPort.AssemblyRequest(
                spec, HostPersonaOverride.NONE, "sess_multi_anchor", history, List.of(toolA),
                null, "Check 4", null, null, null,
                ContextPort.ChannelType.TEXT, 2_600, 400));
        assertEquals(ContextBudgetReport.PressureZone.CLEARED_YELLOW, turn3Yellow.budgetReport().pressureZone());
        assertEquals("t2", turn3Yellow.activeCheckpoint().clearingAnchorMessageId());
        ContentPart.ToolOutput t2OutTurn3 = (ContentPart.ToolOutput) turn3Yellow.messages().stream()
                .filter(m -> "t2".equals(m.id())).findFirst().orElseThrow().parts().get(0);
        assertTrue("YELLOW turn must advance anchor and clear t2", t2OutTurn3.resultJson().startsWith("[tool_result cleared;"));

        // Realtime channels (VOICE_REALTIME / AMBIENT_COMPANION) disable live query embedding
        assembler.assemble(new ContextPort.AssemblyRequest(
                spec, HostPersonaOverride.NONE, "sess_voice", List.of(userMsg("vu1", "What is my schedule?")),
                List.of(), null, "What is my schedule?", null, null, null,
                ContextPort.ChannelType.VOICE_REALTIME, 4_000, 400));
        assertNotNull(memory.lastQuery);
        assertFalse("VOICE_REALTIME must skip blocking live query embedding", memory.lastQuery.allowLiveEmbedding());

        assembler.assemble(new ContextPort.AssemblyRequest(
                spec, HostPersonaOverride.NONE, "sess_ambient", List.of(userMsg("au1", "Remind me")),
                List.of(), null, "Remind me", null, null, null,
                ContextPort.ChannelType.AMBIENT_COMPANION, 4_000, 400));
        assertNotNull(memory.lastQuery);
        assertFalse("AMBIENT_COMPANION must skip blocking live query embedding", memory.lastQuery.allowLiveEmbedding());

        assembler.assemble(new ContextPort.AssemblyRequest(
                spec, HostPersonaOverride.NONE, "sess_text_q", List.of(userMsg("tu1", "Remind me")),
                List.of(), null, "Remind me", null, null, null,
                ContextPort.ChannelType.TEXT, 8_000, 400));
        assertNotNull(memory.lastQuery);
        assertTrue("TEXT channel must keep live query embedding enabled", memory.lastQuery.allowLiveEmbedding());
    }

    @Test
    public void hostPersonaOverrideAppliesChannelSpecificStyleAndSkipsBackgroundTasks() {
        FakeMemoryService memory = new FakeMemoryService();
        memory.coreBlocks.add(new CoreMemoryBlock("USER", "User likes brief answers", 1_000, 1L));
        ContextAssembler assembler = ContextAssembler.builder(memory, new EmptyResourceRegistry()).build();

        HostPersonaOverride layered = new HostPersonaOverride(
                "TestBot",
                "You represent Companion Studio.",
                "Be calm and factual.",
                "Speak in short oral sentences.",
                "Format answers with clean markdown.");

        AgentSpec spec = testAgentSpec("agent.persona", "Base spec instructions.", MemoryPolicy.DEFAULT_CONVERSATIONAL);
        List<AgentMessage> msgs = List.of(userMsg("p1", "Hello"));

        AssembledPrompt textPrompt = assembler.assemble(new ContextPort.AssemblyRequest(
                spec, layered, "s_txt", msgs, List.of(), null, "Hello", null, null, null,
                ContextPort.ChannelType.TEXT, 8_000, 1_000));
        String txt = textPrompt.flatSystemPrompt();
        assertTrue(txt.contains("TestBot"));
        assertTrue(txt.contains("You represent Companion Studio."));
        assertTrue(txt.contains("Be calm and factual."));
        assertTrue(txt.contains("Format answers with clean markdown."));
        assertFalse(txt.contains("Speak in short oral sentences."));

        AssembledPrompt voicePrompt = assembler.assemble(new ContextPort.AssemblyRequest(
                spec, layered, "s_vc", msgs, List.of(), null, "Hello", null, null, null,
                ContextPort.ChannelType.VOICE_REALTIME, 8_000, 1_000));
        String vc = voicePrompt.flatSystemPrompt();
        assertTrue(vc.contains("TestBot"));
        assertTrue(vc.contains("Speak in short oral sentences."));
        assertFalse(vc.contains("Format answers with clean markdown."));

        // AMBIENT_COMPANION keeps generic persona layers but MUST NOT inject voiceChannelStyle or textChannelStyle,
        // and places extraStaticDirective inside ZONE_A_STATIC (before Zone B / Zone C)
        AssembledPrompt ambientPrompt = assembler.assemble(new ContextPort.AssemblyRequest(
                spec, layered, "s_amb", msgs, List.of(), null, "Hello", null, null, "time=10:00",
                ContextPort.ChannelType.AMBIENT_COMPANION, 8_000, 1_000,
                "[MODE: AMBIENT COMPANION]\nDefault to SILENCE."));
        String amb = ambientPrompt.flatSystemPrompt();
        assertTrue(amb.contains("TestBot"));
        assertTrue(amb.contains("Be calm and factual."));
        assertFalse("AMBIENT_COMPANION must NOT inject voiceChannelStyle", amb.contains("Speak in short oral sentences."));
        assertFalse("AMBIENT_COMPANION must NOT inject textChannelStyle", amb.contains("Format answers with clean markdown."));
        PromptBlock zoneAFirst = ambientPrompt.systemBlocks().stream()
                .filter(b -> PromptComposer.BLOCK_ZONE_A_INSTRUCTIONS.equals(b.blockId()))
                .findFirst().orElseThrow();
        assertEquals(PromptZone.ZONE_A_STATIC, zoneAFirst.zone());
        assertTrue("extraStaticDirective must be placed in Zone A instructions",
                zoneAFirst.text().contains("[MODE: AMBIENT COMPANION]"));
        assertTrue("Zone A directive must precede Zone C runtime context",
                amb.indexOf("[MODE: AMBIENT COMPANION]") < amb.indexOf("time=10:00"));

        AssembledPrompt bgPrompt = assembler.assemble(new ContextPort.AssemblyRequest(
                spec, layered, "s_bg", msgs, List.of(), null, "Hello", null, "Custom pref", null,
                ContextPort.ChannelType.BACKGROUND_STRUCTURED, 8_000, 1_000));
        String bg = bgPrompt.flatSystemPrompt();
        assertTrue(bg.contains("Base spec instructions."));
        assertFalse(bg.contains("TestBot"));
        assertFalse(bg.contains("You represent Companion Studio."));
        assertFalse(bg.contains("Be calm and factual."));
        assertFalse(bg.contains("Speak in short oral sentences."));
        assertFalse(bg.contains("Format answers with clean markdown."));
        assertFalse(bg.contains("Custom pref"));
    }

    @Test
    public void estimatedTotalTokensIncludesToolSchemaTokens() {
        ContextAssembler assembler = ContextAssembler.builder(new FakeMemoryService(), new EmptyResourceRegistry()).build();
        AgentSpec spec = testAgentSpec("agent.tools", "Minimal instructions.", MemoryPolicy.DISABLED);
        List<AgentMessage> msgs = List.of(userMsg("t1", "Hi"));
        ToolSpec verboseTool = new ToolSpec(
                "query_catalog",
                "Search the entire product catalog with detailed filters and pagination.",
                "{\"type\":\"object\",\"properties\":{\"query\":{\"type\":\"string\",\"description\":\"keywords\"},\"limit\":{\"type\":\"integer\"}}}",
                ToolCategory.EXTERNAL_SERVICE, ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.READ_ONLY_LOCAL, ToolOrigin.BUILTIN_CORE,
                ToolRiskTier.TIER_0_READ_ONLY, 5_000L, Set.of());

        AssembledPrompt withoutTools = assembler.assemble(new ContextPort.AssemblyRequest(
                spec, HostPersonaOverride.NONE, "s_no_tools", msgs, List.of(),
                null, "Hi", null, null, null, ContextPort.ChannelType.TEXT, 8_000, 1_000));
        AssembledPrompt withTools = assembler.assemble(new ContextPort.AssemblyRequest(
                spec, HostPersonaOverride.NONE, "s_with_tools", msgs, List.of(verboseTool),
                null, "Hi", null, null, null, ContextPort.ChannelType.TEXT, 8_000, 1_000));

        int expectedToolTokens = assembler.tokenMeter().estimateTools(List.of(verboseTool));
        assertTrue("estimatedTotalTokens must include native tool schema tokens",
                withTools.budgetReport().estimatedTotalTokens()
                        >= withoutTools.budgetReport().estimatedTotalTokens() + expectedToolTokens);
    }

    @Test
    public void forkForSubAgentProducesCleanIsolatedContextWithoutParentHistoryPollution() {
        FakeMemoryService memory = new FakeMemoryService();
        memory.coreBlocks.add(new CoreMemoryBlock("USER", "Prefers structured output", 1_000, 1L));
        FakeSkillPort skillPort = new FakeSkillPort();
        skillPort.available.add(new SkillManifest(
                "research_skill", "Synthesize documents", "1.0.0", null, "builtin",
                SkillSourcePriority.BUILTIN_ASSETS, Set.of(), Set.of(), Set.of(), List.of(), "h_r"));
        // 主会话激活了一个技能，子会话未激活
        skillPort.activatedBySession.put("parent_sess", List.of(
                new ActivatedSkillPayload("parent_only_skill", "1.0.0", "SECRET_PARENT_SKILL_BODY", List.of(), 100L)));

        CompactionCheckpointStore cpStore = CompactionCheckpointStore.inMemory();
        cpStore.save(new CompactionCheckpoint("parent_sess", "pm_9", 9, "PARENT_PRIVATE_SUMMARY", 500L));

        WorkingBeliefSnapshot parentBelief = new WorkingBeliefSnapshot(
                1L,
                List.of(new WorkingBeliefSnapshot.ActiveTaskBrief(
                        "t1", "PARENT_BELIEF_TASK", SlowBrainTaskStatus.REASONING, 1L)),
                List.of(),
                List.of(),
                1L);

        ContextAssembler assembler = ContextAssembler.builder(memory, new EmptyResourceRegistry())
                .skillPort(skillPort)
                .beliefSupplier(() -> parentBelief)
                .checkpointStore(cpStore)
                .clock(() -> 2_000L)
                .build();

        Set<ModelCapability> capturedCaps = new LinkedHashSet<>();
        AgentDescriptor desc = new AgentDescriptor(
                "agent.sub.researcher", "agent.sub.researcher", "Test agent", AgentArchetype.TURN_BASED,
                ExecutionChannel.TEXT_CONCURRENT, 10,
                Set.of(Modality.TEXT), Set.of(Modality.TEXT), Set.of());
        ModelRequirement req = new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_CHAT,
                Set.of(ModelCapability.TEXT_STREAM),
                Set.of(),
                ModelTier.BALANCED,
                8_000);
        AgentSpec subSpec = new AgentSpec(
                desc,
                caps -> {
                    capturedCaps.addAll(caps);
                    return "You are a focused research sub-agent.";
                },
                Map.of(ModelRole.PRIMARY, req),
                ToolPolicy.CONVERSATIONAL_STANDARD,
                List.of(),
                List.of(),
                MemoryPolicy.DISABLED,
                List.of());
        ToolSpec subTool = tool("read_artifact", "Read spilled artifact slice");
        Set<ModelCapability> actualCaps = Set.of(ModelCapability.TEXT_STREAM, ModelCapability.TOOL_CALLING);

        AssembledPrompt forked = assembler.forkForSubAgent(new ContextPort.SubAgentForkRequest(
                subSpec,
                HostPersonaOverride.named("ResearchSub"),
                "child_sess_1",
                "Inspect artifact://file/s1/r1/1.json and summarize errors.",
                "Relevant excerpt: build failed at ContextAssemblerTest.",
                List.of(subTool),
                actualCaps,
                16_000));

        assertEquals("forkForSubAgent must pass actual activeModelCapabilities", actualCaps, capturedCaps);

        assertEquals(1, forked.messages().size());
        assertEquals(AgentMessage.Role.USER, forked.messages().get(0).role());
        assertEquals("Inspect artifact://file/s1/r1/1.json and summarize errors.",
                forked.messages().get(0).plainText());
        assertNull(forked.activeCheckpoint());

        String flatSystem = forked.flatSystemPrompt();
        assertTrue(flatSystem.contains("You are a focused research sub-agent."));
        assertTrue(flatSystem.contains("ResearchSub"));
        assertTrue(flatSystem.contains("read_artifact"));
        assertTrue(flatSystem.contains("<available_skills>"));
        assertTrue(flatSystem.contains("Relevant excerpt: build failed at ContextAssemblerTest."));

        // 零主会话污染：不含主会话检查点、主会话信念板、主会话已激活技能、也不越权读取被禁用的 CoreMemory
        assertFalse(flatSystem.contains("PARENT_PRIVATE_SUMMARY"));
        assertFalse(flatSystem.contains("PARENT_BELIEF_TASK"));
        assertFalse(flatSystem.contains("SECRET_PARENT_SKILL_BODY"));
        assertFalse(flatSystem.contains("Prefers structured output"));
    }

    private static AgentSpec testAgentSpec(String id, String instructions, MemoryPolicy memoryPolicy) {
        AgentDescriptor desc = new AgentDescriptor(
                id, id, "Test agent", AgentArchetype.TURN_BASED,
                ExecutionChannel.TEXT_CONCURRENT, 10,
                Set.of(Modality.TEXT), Set.of(Modality.TEXT), Set.of());
        ModelRequirement req = new ModelRequirement(
                ModelCapabilitySlot.DEFAULT_CHAT,
                Set.of(ModelCapability.TEXT_STREAM),
                Set.of(),
                ModelTier.BALANCED,
                8_000);
        return new AgentSpec(
                desc,
                caps -> instructions,
                Map.of(ModelRole.PRIMARY, req),
                ToolPolicy.CONVERSATIONAL_STANDARD,
                List.of(),
                List.of(),
                memoryPolicy,
                List.of());
    }

    private static ToolSpec tool(String name, String description) {
        return new ToolSpec(
                name, description, ToolSpec.EMPTY_OBJECT_SCHEMA,
                ToolCategory.EXTERNAL_SERVICE, ToolExecutionClass.INTERACTIVE_TURN,
                ToolAnnotations.READ_ONLY_LOCAL, ToolOrigin.BUILTIN_CORE,
                ToolRiskTier.TIER_0_READ_ONLY, 5_000L, Set.of());
    }

    private static AgentMessage userMsg(String id, String text) {
        return new AgentMessage(id, AgentMessage.Role.USER, List.of(new ContentPart.Text(text)),
                AgentMessage.Status.COMPLETE, "agent.main", null, AgentUsage.EMPTY, null, null, 1L, 1L);
    }

    private static AgentMessage assistantTextMsg(String id, String text) {
        return new AgentMessage(id, AgentMessage.Role.ASSISTANT, List.of(new ContentPart.Text(text)),
                AgentMessage.Status.COMPLETE, "agent.main", null, AgentUsage.EMPTY, null,
                AgentMessage.FinishReason.STOP, 1L, 1L);
    }

    private static AgentMessage assistantCallMsg(String id, String callId, String toolName) {
        return assistantCallMsg(id, callId, toolName, "{}");
    }

    private static AgentMessage assistantCallMsg(String id, String callId, String toolName, String argsJson) {
        return new AgentMessage(id, AgentMessage.Role.ASSISTANT,
                List.of(new ContentPart.ToolInvocation(callId, toolName, argsJson)),
                AgentMessage.Status.COMPLETE, "agent.main", null, AgentUsage.EMPTY, null,
                AgentMessage.FinishReason.TOOL_CALLS, 1L, 1L);
    }

    private static AgentMessage toolMsg(String id, String callId, String toolName, String json) {
        return new AgentMessage(id, AgentMessage.Role.TOOL,
                List.of(new ContentPart.ToolOutput(callId, toolName, json, false)),
                AgentMessage.Status.COMPLETE, "agent.main", null, AgentUsage.EMPTY, null, null, 1L, 1L);
    }

    private static final class EmptyResourceRegistry implements ResourceRegistry {
        @NonNull
        @Override
        public AgentSubscription register(@NonNull ResourceProvider provider) {
            return () -> {
            };
        }

        @NonNull
        @Override
        public List<ResourceDescriptor> listAll() {
            return List.of();
        }

        @Override
        public void read(@NonNull String uri, @NonNull ResourceProvider.ResourceCallback callback) {
            callback.onError("not found");
        }
    }

    private static final class FakeSkillPort implements SkillPort {
        final List<SkillManifest> available = new ArrayList<>();
        final Map<String, List<ActivatedSkillPayload>> activatedBySession = new LinkedHashMap<>();

        @NonNull
        @Override
        public List<SkillManifest> listAvailableForAgent(@NonNull String agentId, @NonNull Set<String> availableTools) {
            return List.copyOf(available);
        }

        @NonNull
        @Override
        public String renderLevel1CatalogPrompt(@NonNull List<SkillManifest> availableSkills) {
            return PromptComposer.renderLevel1SkillCatalog(availableSkills);
        }

        @NonNull
        @Override
        public ActivatedSkillPayload activate(@NonNull String sessionId, @NonNull String skillName) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean deactivate(@NonNull String sessionId, @NonNull String skillName) {
            return false;
        }

        @NonNull
        @Override
        public SkillResourcePayload readResource(
                @NonNull String sessionId, @NonNull String skillName, @NonNull String relativePath) {
            throw new UnsupportedOperationException();
        }

        @NonNull
        @Override
        public List<ActivatedSkillPayload> listActivatedInSession(@NonNull String sessionId) {
            return activatedBySession.getOrDefault(sessionId, List.of());
        }

        @Override
        public void clearSession(@NonNull String sessionId) {
            activatedBySession.remove(sessionId);
        }

        @Override
        public void onAvailableToolsChanged(@NonNull Set<String> availableToolNames) {
        }
    }

    private static final class FakeMemoryService implements MemoryService {
        final List<CoreMemoryBlock> coreBlocks = new ArrayList<>();
        final List<MemoryHit> hits = new ArrayList<>();
        @Nullable
        MemoryQuery lastQuery;
        boolean enabled = true;
        String rules = "";

        @NonNull
        @Override
        public MemoryBackendMode mode() {
            return MemoryBackendMode.DOCUMENT_VAULT;
        }

        @Override
        public boolean isEnabled() {
            return enabled;
        }

        @Override
        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        @NonNull
        @Override
        public String loadRules() {
            return rules;
        }

        @Override
        public void saveRules(@NonNull String rulesMarkdown) {
            this.rules = rulesMarkdown;
        }

        @NonNull
        @Override
        public List<CoreMemoryBlock> listCoreBlocks() {
            return List.copyOf(coreBlocks);
        }

        @Override
        public void updateCoreBlock(@NonNull String key, @NonNull String content, int maxChars) {
        }

        @Override
        public void recordEpisode(@NonNull MemoryEpisode episode) {
        }

        @NonNull
        @Override
        public MemoryFact saveFact(
                @NonNull MemoryScope scope,
                @NonNull MemoryCategory category,
                @NonNull String title,
                @NonNull String content,
                @NonNull List<String> tags,
                @NonNull List<String> links,
                double importance,
                @Nullable String sourceEpisodeId) {
            throw new UnsupportedOperationException();
        }

        @NonNull
        @Override
        public List<MemoryHit> retrieve(@NonNull MemoryQuery query) {
            this.lastQuery = query;
            return List.copyOf(hits);
        }

        @NonNull
        @Override
        public List<MemoryEpisode> recentEpisodes(int limit) {
            return List.of();
        }

        @Override
        public void upsertFact(@NonNull MemoryFact fact) {
        }

        @NonNull
        @Override
        public String exportMarkdownReport() {
            return "";
        }

        @NonNull
        @Override
        public List<MemoryFact> listActiveFacts(@Nullable MemoryScope scope) {
            return List.of();
        }

        @Override
        public void deleteFact(@NonNull String factId) {
        }

        @Override
        public void compact() {
        }

        @Override
        public void clearAll() {
            coreBlocks.clear();
            hits.clear();
        }
    }
}
