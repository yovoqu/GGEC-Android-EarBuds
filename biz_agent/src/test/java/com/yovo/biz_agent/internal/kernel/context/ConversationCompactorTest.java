package com.yovo.biz_agent.internal.kernel.context;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import androidx.annotation.NonNull;

import com.yovo.biz_agent.internal.port.AgentLogger;
import com.yovo.biz_agent.internal.port.ArtifactSpillPort;
import com.yovo.biz_agent.model.context.CompactionCheckpoint;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

public final class ConversationCompactorTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void greenAndYellowZonesReusePersistedCheckpointWithZeroRecomputation() throws Exception {
        File storageRoot = tempFolder.newFolder("cp_reuse");
        CompactionCheckpointStore store = CompactionCheckpointStore.fileBacked(storageRoot, AgentLogger.SILENT);
        CalibratedTokenMeter meter = new CalibratedTokenMeter();
        AtomicInteger llmCalls = new AtomicInteger(0);

        ConversationCompactor compactor = new ConversationCompactor(
                store,
                meter,
                (sessionId, prev, turns, maxChars) -> {
                    llmCalls.incrementAndGet();
                    return "Goal:\n- Build Context Engine\nDecisions:\n- Keep Zone A frozen\nOpenTasks:\n- Write tests\nKeyFacts:\n- Turn 1..2 done\nArtifacts:\n- none";
                },
                () -> 10_000L);

        List<AgentMessage> fullHistory = buildConversationTurns(5);

        // 橙区首次压缩前 3 组
        ConversationCompactor.IncrementalCompactionResult first =
                compactor.compactIncremental("sess_cache", fullHistory, null, 80);
        assertTrue(first.compacted());
        assertTrue(first.usedLlm());
        assertNotNull(first.checkpoint());
        assertEquals(1, llmCalls.get());

        // 模拟重启后从原子文件存储重新加载（验证 AtomicFileCodec 持久化）
        CompactionCheckpointStore reloadedStore = CompactionCheckpointStore.fileBacked(storageRoot, AgentLogger.SILENT);
        ConversationCompactor reloadedCompactor = new ConversationCompactor(
                reloadedStore,
                meter,
                (sessionId, prev, turns, maxChars) -> {
                    llmCalls.incrementAndGet();
                    return "SHOULD NOT BE CALLED";
                },
                () -> 20_000L);

        // 绿区/黄区直接 applyCheckpoint：零重算、零 LLM 调用、跳过 upToMessageId 及之前全部历史
        ConversationCompactor.CheckpointSlice slice = reloadedCompactor.applyCheckpoint("sess_cache", fullHistory);
        assertEquals(first.checkpoint(), slice.checkpoint());
        assertEquals(first.remainingMessages(), slice.activeMessages());
        assertEquals(fullHistory.size() - first.remainingMessages().size(), slice.skippedMessageCount());
        assertEquals("Checkpoint reuse must never invoke LLM compactor", 1, llmCalls.get());
    }

    @Test
    public void orangeZoneFallsBackToStructuredHeuristicWhenLlmFailsAndPreservesArtifacts() {
        CompactionCheckpointStore store = CompactionCheckpointStore.inMemory();
        CalibratedTokenMeter meter = new CalibratedTokenMeter();

        ConversationCompactor compactor = new ConversationCompactor(
                store,
                meter,
                (sessionId, prev, turns, maxChars) -> {
                    throw new IllegalStateException("Offline: upstream unreachable");
                },
                () -> 5_000L);

        List<AgentMessage> history = new ArrayList<>();
        history.add(userMsg("u1", "Analyze build failure logs and decide next step"));
        history.add(assistantToolCallMsg("a1_call", "call_1", "fetch_build_log"));
        history.add(toolResultMsg("t1", "call_1", "fetch_build_log",
                "{\"artifact\":\"artifact://file/s1/r1/1-build.log\",\"error\":\"missing import\"}", true));
        history.add(assistantTextMsg("a1_done", "We decided to fix imports first. TODO: rerun unit tests."));

        history.add(userMsg("u2", "Now inspect ContextAssembler"));
        history.add(assistantTextMsg("a2_done", "Confirmed four-state FSM design."));

        history.add(userMsg("u3", "Latest active user question"));
        history.add(assistantTextMsg("a3_done", "Latest active answer."));

        ConversationCompactor.IncrementalCompactionResult result =
                compactor.compactIncremental("sess_offline", history, null, 60);

        assertTrue(result.compacted());
        assertFalse("Fallback must mark usedLlm=false", result.usedLlm());
        assertNotNull(result.checkpoint());
        String summary = result.checkpoint().structuredSummary();
        assertTrue(summary.contains("Goal:"));
        assertTrue(summary.contains("Decisions:"));
        assertTrue(summary.contains("OpenTasks:"));
        assertTrue(summary.contains("KeyFacts:"));
        assertTrue(summary.contains("Artifacts:"));
        assertTrue("Structured heuristic summary must preserve artifact:// URI",
                summary.contains("artifact://file/s1/r1/1-build.log"));
        assertTrue(AtomicTurnGroup.hasValidToolPairing(result.remainingMessages()));
    }

    @Test
    public void redZoneEmergencyTrimNeverSplitsToolCallsAndToolResults() {
        ConversationCompactor compactor = new ConversationCompactor(
                CompactionCheckpointStore.inMemory(),
                new CalibratedTokenMeter(),
                null,
                () -> 1_000L);

        List<AgentMessage> history = new ArrayList<>();
        // Turn 1: 含工具调用配对
        history.add(userMsg("u1", "Check weather in Beijing " + "W".repeat(400)));
        history.add(assistantToolCallMsg("a1_call", "call_w", "get_weather"));
        history.add(toolResultMsg("t1", "call_w", "get_weather", "{\"temp\":12,\"raw\":\"" + "D".repeat(500) + "\"}", false));
        history.add(assistantTextMsg("a1_final", "It is 12C in Beijing."));

        // Turn 2: 含多步连续工具调用配对
        history.add(userMsg("u2", "Search schedule and calendar " + "C".repeat(400)));
        history.add(assistantToolCallMsg("a2_call_1", "call_c1", "list_events"));
        history.add(toolResultMsg("t2_1", "call_c1", "list_events", "{\"events\":\"" + "E".repeat(600) + "\"}", false));
        history.add(assistantToolCallMsg("a2_call_2", "call_c2", "list_tasks"));
        history.add(toolResultMsg("t2_2", "call_c2", "list_tasks", "{\"tasks\":\"" + "T".repeat(600) + "\"}", false));
        history.add(assistantTextMsg("a2_final", "You have 2 events and 3 tasks."));

        // 极紧红区预算：先丢弃整组 Turn 1，再在单组内仅丢弃完整 [ASSISTANT(call_c1), TOOL(t2_1)] 配对
        ConversationCompactor.EmergencyTrimResult trimmed = compactor.emergencyTrim(history, 260);
        assertTrue(trimmed.trimmed());
        assertFalse(trimmed.messages().isEmpty());
        assertEquals("Opening message must never be an orphaned TOOL", AgentMessage.Role.USER, trimmed.messages().get(0).role());
        assertTrue("All remaining TOOL messages must preserve exact matching ASSISTANT(ToolInvocation)",
                AtomicTurnGroup.hasValidToolPairing(trimmed.messages()));
    }

    @Test
    public void singleOversizedGroupOffloadsOldestLargeToolOutputToSpillPort() {
        List<String> spilledLabels = new ArrayList<>();
        ArtifactSpillPort spillPort = new ArtifactSpillPort() {
            @NonNull
            @Override
            public SpilledArtifact spill(
                    @NonNull String sessionId,
                    @NonNull String runId,
                    @NonNull String label,
                    @NonNull String mimeType,
                    @NonNull byte[] bytes) {
                spilledLabels.add(label);
                return new SpilledArtifact(
                        "artifact://mem/" + sessionId + "/" + label, mimeType, bytes.length, "preview");
            }

            @Override
            public String readSlice(@NonNull String uri, int offset, int maxChars) {
                return null;
            }
        };

        ConversationCompactor compactor = new ConversationCompactor(
                CompactionCheckpointStore.inMemory(),
                new CalibratedTokenMeter(),
                null,
                spillPort,
                () -> 9_000L,
                ConversationCompactor.MAX_COMPACTION_SUMMARY_CHARS);

        List<AgentMessage> singleGroup = List.of(
                userMsg("u1", "Analyze massive log dump"),
                assistantToolCallMsg("a1", "call_big", "dump_logs"),
                toolResultMsg("t1", "call_big", "dump_logs", "{\"logs\":\"" + "Z".repeat(4_000) + "\"}", false),
                assistantTextMsg("a2", "Summary done."));

        ConversationCompactor.IncrementalCompactionResult res =
                compactor.compactIncremental("sess_single", singleGroup, null, 200);

        assertTrue("Single oversized group must offload large tool outputs instead of no-oping", res.compacted());
        assertFalse(res.usedLlm());
        assertEquals(List.of("dump_logs_call_big"), spilledLabels);
        assertTrue(AtomicTurnGroup.hasValidToolPairing(res.remainingMessages()));
        assertNotNull(res.checkpoint());
        assertEquals("artifact://mem/sess_single/dump_logs_call_big",
                res.checkpoint().offloadedToolArtifacts().get("call_big"));
        ContentPart.ToolOutput offloaded = (ContentPart.ToolOutput) res.remainingMessages().get(2).parts().get(0);
        assertTrue(offloaded.resultJson().contains("artifact://mem/sess_single/dump_logs_call_big"));

        // Re-running single-group offload on the original history with persisted checkpoint MUST be idempotent (zero duplicate spills)
        ConversationCompactor.IncrementalCompactionResult resRepeat =
                compactor.compactIncremental("sess_single", singleGroup, res.checkpoint(), 200);
        assertTrue(resRepeat.compacted());
        assertEquals("Persisted offloadedToolArtifacts must prevent duplicate spills on repeat turns",
                1, spilledLabels.size());
        ContentPart.ToolOutput offloadedRepeat = (ContentPart.ToolOutput) resRepeat.remainingMessages().get(2).parts().get(0);
        assertTrue(offloadedRepeat.resultJson().contains("artifact://mem/sess_single/dump_logs_call_big"));
    }

    @Test
    public void sequentialHeuristicCompactionsEvictOldestEntriesAndRetainRecentDecisionsTasksAndFacts() throws Exception {
        File storageRoot = tempFolder.newFolder("cp_seq_heuristic");
        CompactionCheckpointStore store = CompactionCheckpointStore.fileBacked(storageRoot, AgentLogger.SILENT);
        ConversationCompactor compactor = new ConversationCompactor(
                store,
                new CalibratedTokenMeter(),
                null,
                () -> 15_000L,
                2_400);

        // Perform 4 sequential compactions with distinct decisions, open tasks, key facts, and artifacts
        CompactionCheckpoint cp = null;
        for (int round = 1; round <= 4; round++) {
            List<AgentMessage> batch = new ArrayList<>();
            for (int k = 1; k <= 3; k++) {
                int idx = (round - 1) * 3 + k;
                batch.add(userMsg("seq_u_" + idx,
                        "Goal round " + idx + ": TODO finish milestone_" + idx + " and verify specs " + "Q".repeat(260)));
                batch.add(assistantToolCallMsg("seq_ac_" + idx, "call_" + idx, "run_check"));
                batch.add(toolResultMsg("seq_t_" + idx, "call_" + idx, "run_check",
                        "{\"artifact\":\"artifact://file/s/r/art_" + idx + ".log\",\"ok\":true}", false));
                batch.add(assistantTextMsg("seq_a_" + idx,
                        "We decided to adopt strategy_" + idx + ". Next step: follow up task_" + idx + ". " + "A".repeat(260)));
            }
            ConversationCompactor.IncrementalCompactionResult res =
                    compactor.compactIncremental("sess_seq", batch, cp, 120);
            assertTrue("Round " + round + " must compact", res.compacted());
            assertNotNull(res.checkpoint());
            cp = res.checkpoint();
        }

        assertNotNull(cp);
        String summary = cp.structuredSummary();
        // Latest rounds' decisions, tasks, facts, and artifacts must be retained (not frozen after round 2!)
        assertTrue("Most recent decision must be retained after 4 sequential compactions: " + summary,
                summary.contains("strategy_10") || summary.contains("strategy_11"));
        assertTrue("Most recent open task must be retained after 4 sequential compactions: " + summary,
                summary.contains("milestone_10") || summary.contains("milestone_11")
                        || summary.contains("task_10") || summary.contains("task_11"));
        assertTrue("Most recent artifact URI must be retained: " + summary,
                summary.contains("art_10.log") || summary.contains("art_11.log"));

        // Verify FileCompactionCheckpointStore round-trips offloadedToolArtifacts cleanly
        CompactionCheckpoint withOffloads = cp.withOffloadedToolArtifacts(
                Map.of("call_x", "artifact://file/s/r/call_x.json"), 16_000L);
        store.save(withOffloads);
        CompactionCheckpointStore reloaded = CompactionCheckpointStore.fileBacked(storageRoot, AgentLogger.SILENT);
        CompactionCheckpoint loaded = reloaded.load("sess_seq");
        assertNotNull(loaded);
        assertEquals("artifact://file/s/r/call_x.json", loaded.offloadedToolArtifacts().get("call_x"));
    }

    @Test
    public void staticCompactPreservesAtomicTurnGroupsAndPrunesStaleTools() {
        List<AgentMessage> history = new ArrayList<>();
        history.add(userMsg("u1", "Check the scene in front of me"));
        history.add(assistantToolCallMsg("a1_call", "call_1", "take_photo"));
        history.add(toolResultWithBigJsonAndImage("t1", "call_1", "take_photo", "x".repeat(1_200)));
        history.add(assistantTextMsg("a1_final", "I see a coffee mug on your desk."));

        for (int i = 2; i <= 6; i++) {
            history.add(userMsg("u" + i, "Follow up question number " + i + " about project timeline and details."));
            history.add(assistantTextMsg("a" + i, "Concise answer number " + i + " covering your next milestone."));
        }

        ConversationCompactor.CompactedHistory wide = ConversationCompactor.compact(history, 8_000);
        assertEquals(0, wide.evictedGroupCount());
        assertEquals(1, wide.prunedToolOutputs());
        AgentMessage prunedTool = wide.keptMessages().stream()
                .filter(m -> "t1".equals(m.id()))
                .findFirst()
                .orElseThrow();
        assertTrue(prunedTool.parts().stream().noneMatch(p -> p instanceof ContentPart.Image));
        ContentPart.ToolOutput prunedOut = (ContentPart.ToolOutput) prunedTool.parts().get(0);
        assertTrue(prunedOut.resultJson().contains("tool_result cleared"));
        assertTrue(prunedOut.resultJson().contains("media_omitted=true"));

        ConversationCompactor.CompactedHistory tight = ConversationCompactor.compact(history, 120);
        assertTrue(tight.evictedGroupCount() > 0);
        assertNotNull(tight.rollingSummary());
        assertTrue(tight.rollingSummary().length() <= ConversationCompactor.MAX_COMPACTION_SUMMARY_CHARS);
        assertTrue(AtomicTurnGroup.hasValidToolPairing(tight.keptMessages()));
    }

    private static List<AgentMessage> buildConversationTurns(int turns) {
        List<AgentMessage> out = new ArrayList<>();
        for (int i = 1; i <= turns; i++) {
            out.add(userMsg("u" + i, "User turn " + i + ": please discuss architecture milestone " + i + " in detail."));
            out.add(assistantTextMsg("a" + i, "Assistant turn " + i + ": confirmed design decision for milestone " + i + "."));
        }
        return out;
    }

    private static AgentMessage userMsg(String id, String text) {
        return new AgentMessage(id, AgentMessage.Role.USER, List.of(new ContentPart.Text(text)),
                AgentMessage.Status.COMPLETE, "agent.yobot", null, AgentUsage.EMPTY, null, null, 1L, 1L);
    }

    private static AgentMessage assistantTextMsg(String id, String text) {
        return new AgentMessage(id, AgentMessage.Role.ASSISTANT, List.of(new ContentPart.Text(text)),
                AgentMessage.Status.COMPLETE, "agent.yobot", null, AgentUsage.EMPTY, null,
                AgentMessage.FinishReason.STOP, 1L, 1L);
    }

    private static AgentMessage assistantToolCallMsg(String id, String callId, String toolName) {
        return new AgentMessage(id, AgentMessage.Role.ASSISTANT,
                List.of(new ContentPart.ToolInvocation(callId, toolName, "{}")),
                AgentMessage.Status.COMPLETE, "agent.yobot", null, AgentUsage.EMPTY, null,
                AgentMessage.FinishReason.TOOL_CALLS, 1L, 1L);
    }

    private static AgentMessage toolResultMsg(
            String id, String callId, String toolName, String json, boolean error) {
        return new AgentMessage(id, AgentMessage.Role.TOOL,
                List.of(new ContentPart.ToolOutput(callId, toolName, json, error)),
                AgentMessage.Status.COMPLETE, "agent.yobot", null, AgentUsage.EMPTY, null, null, 1L, 1L);
    }

    private static AgentMessage toolResultWithBigJsonAndImage(
            String id, String callId, String toolName, String payload) {
        return new AgentMessage(id, AgentMessage.Role.TOOL,
                List.of(
                        new ContentPart.ToolOutput(callId, toolName, "{\"data\":\"" + payload + "\"}", false),
                        new ContentPart.Image(new byte[]{1, 2, 3, 4}, "image/jpeg", 1L)),
                AgentMessage.Status.COMPLETE, "agent.yobot", null, AgentUsage.EMPTY, null, null, 1L, 1L);
    }
}
