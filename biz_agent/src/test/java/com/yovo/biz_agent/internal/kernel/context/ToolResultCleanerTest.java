package com.yovo.biz_agent.internal.kernel.context;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public final class ToolResultCleanerTest {

    @Test
    public void keepsRecentToolResultsProtectsExcludedToolsAndPreservesArtifactUri() {
        CalibratedTokenMeter meter = new CalibratedTokenMeter();
        ToolResultCleaner cleaner = new ToolResultCleaner(ToolResultCleaner.Config.DEFAULT, meter);

        List<AgentMessage> history = new ArrayList<>();

        // Turn 1: 受保护工具 activate_skill（即便非常大且很早，也绝不可清理）
        String bigSkillPayload = "{\"skill\":\"planner\",\"body\":\"" + "S".repeat(12_000) + "\"}";
        history.add(userMsg("u1", "Activate planner skill"));
        history.add(assistantCall("a1", "call_skill", "activate_skill"));
        history.add(toolMsg("t1", "call_skill", "activate_skill", bigSkillPayload, null, false));
        history.add(assistantText("a1_f", "Planner activated."));

        // Turn 2: 旧工具输出含 artifact:// 引用且体积巨大（应被清理并保留 artifact:// URI 与 call_id）
        String artifactUri = "artifact://file/sess_1/run_1/1-fetch_logs.json";
        String bigLogsPayload = "{\"artifact\":\"" + artifactUri + "\",\"entries\":\"" + "L".repeat(12_000) + "\"}";
        history.add(userMsg("u2", "Fetch full logs"));
        history.add(assistantCall("a2", "call_logs", "fetch_logs"));
        history.add(toolMsg("t2", "call_logs", "fetch_logs", bigLogsPayload, artifactUri, true));
        history.add(assistantText("a2_f", "Logs analyzed."));

        // Turn 3: 受保护工具 read_artifact（绝不可清理）
        String bigArtifactSlice = "{\"uri\":\"" + artifactUri + "\",\"slice\":\"" + "A".repeat(10_000) + "\"}";
        history.add(userMsg("u3", "Read slice 1"));
        history.add(assistantCall("a3", "call_read_art", "read_artifact"));
        history.add(toolMsg("t3", "call_read_art", "read_artifact", bigArtifactSlice, null, false));
        history.add(assistantText("a3_f", "Read slice 1."));

        // Turns 4, 5, 6: 最近 3 条工具结果（keepRecentToolResults = 3，必须原样保留）
        for (int i = 4; i <= 6; i++) {
            String recentPayload = "{\"turn\":" + i + ",\"data\":\"" + "R".repeat(8_000) + "\"}";
            history.add(userMsg("u" + i, "Query " + i));
            history.add(assistantCall("a" + i, "call_" + i, "search_docs"));
            history.add(toolMsg("t" + i, "call_" + i, "search_docs", recentPayload, null, false));
            history.add(assistantText("a" + i + "_f", "Done " + i));
        }

        ToolResultCleaner.CleaningResult result = cleaner.clean(history);

        assertTrue("Cleaning must apply when savings >= 2000 tokens", result.applied());
        assertEquals("Only fetch_logs outside keepRecent=3 and excludeTools should be cleared", 1, result.clearedCount());
        assertTrue(result.estimatedTokensSaved() >= ToolResultCleaner.Config.DEFAULT.clearAtLeastTokens());
        assertTrue("Tool call/result pairing must remain 100% valid",
                AtomicTurnGroup.hasValidToolPairing(result.messages()));

        // 验证 activate_skill 与 read_artifact 原样受保护
        AgentMessage skillTool = findById(result.messages(), "t1");
        assertEquals(bigSkillPayload, firstToolOutput(skillTool).resultJson());

        AgentMessage readArtifactTool = findById(result.messages(), "t3");
        assertEquals(bigArtifactSlice, firstToolOutput(readArtifactTool).resultJson());

        // 验证 fetch_logs 已被清理、移除重图、保留 call_id 和 artifact:// URI
        AgentMessage clearedLogs = findById(result.messages(), "t2");
        ContentPart.ToolOutput clearedOut = firstToolOutput(clearedLogs);
        assertEquals("call_logs", clearedOut.callId());
        assertEquals("fetch_logs", clearedOut.toolName());
        assertTrue(clearedOut.resultJson().startsWith("[tool_result cleared; tool=fetch_logs;"));
        assertTrue(clearedOut.resultJson().contains("artifact=" + artifactUri));
        assertTrue(clearedOut.resultJson().contains("media_omitted=true"));
        assertTrue(clearedLogs.parts().stream().noneMatch(p -> p instanceof ContentPart.Image));

        // 验证最近 3 条工具结果（t4, t5, t6）保持原文未动
        for (int i = 4; i <= 6; i++) {
            AgentMessage recent = findById(result.messages(), "t" + i);
            assertFalse(firstToolOutput(recent).resultJson().startsWith("[tool_result cleared;"));
        }
    }

    @Test
    public void skipsClearingWhenEstimatedSavingsBelowClearAtLeastThreshold() {
        CalibratedTokenMeter meter = new CalibratedTokenMeter();
        ToolResultCleaner cleaner = new ToolResultCleaner(ToolResultCleaner.Config.DEFAULT, meter);

        List<AgentMessage> history = new ArrayList<>();
        // 5 条小型工具结果：超出 keepRecent=3 的前 2 条节省远小于 2000 tokens
        for (int i = 1; i <= 5; i++) {
            history.add(userMsg("u" + i, "Ping " + i));
            history.add(assistantCall("a" + i, "c" + i, "check_status"));
            history.add(toolMsg("t" + i, "c" + i, "check_status", "{\"ok\":true,\"note\":\"short payload " + i + "\"}", null, false));
            history.add(assistantText("af" + i, "Status OK"));
        }

        ToolResultCleaner.CleaningResult result = cleaner.clean(history);

        assertFalse("Must NOT mutate history when savings < clearAtLeastTokens", result.applied());
        assertEquals(0, result.clearedCount());
        assertEquals(0, result.estimatedTokensSaved());
        assertEquals(history, result.messages());
    }

    @Test
    public void anchoredClearingOnlyAdvancesWhenNewSavingsReachThreshold() {
        CalibratedTokenMeter meter = new CalibratedTokenMeter();
        ToolResultCleaner cleaner = new ToolResultCleaner(ToolResultCleaner.Config.DEFAULT, meter);

        List<AgentMessage> history = new ArrayList<>();
        // Turn 1: 大体积工具结果 -> 触发首次锚点推进至 t1
        history.add(userMsg("u1", "Fetch big dump 1"));
        history.add(assistantCall("a1", "c1", "fetch_logs"));
        history.add(toolMsg("t1", "c1", "fetch_logs", "{\"body\":\"" + "A".repeat(12_000) + "\"}", null, false));
        history.add(assistantText("a1_f", "Done 1"));
        // Turns 2-4: 最近 3 条保留
        for (int i = 2; i <= 4; i++) {
            history.add(userMsg("u" + i, "Ping " + i));
            history.add(assistantCall("a" + i, "c" + i, "check_status"));
            history.add(toolMsg("t" + i, "c" + i, "check_status", "{\"ok\":true,\"note\":\"small " + i + "\"}", null, false));
            history.add(assistantText("af" + i, "OK " + i));
        }

        ToolResultCleaner.CleaningResult pass1 = cleaner.cleanAnchored(history, null);
        assertTrue(pass1.applied());
        assertTrue(pass1.anchorAdvanced());
        assertEquals("t1", pass1.nextAnchorMessageId());

        // Turn 5: 新增 1 条小型工具结果，使 t2 离开 keepRecent=3，但 t2 节省远小于 2000 tokens
        history.add(userMsg("u5", "Ping 5"));
        history.add(assistantCall("a5", "c5", "check_status"));
        history.add(toolMsg("t5", "c5", "check_status", "{\"ok\":true,\"note\":\"small 5\"}", null, false));
        history.add(assistantText("af5", "OK 5"));

        ToolResultCleaner.CleaningResult pass2 = cleaner.cleanAnchored(history, pass1.nextAnchorMessageId());
        assertTrue(pass2.applied()); // 确定性重放锚点 t1
        assertFalse("Anchor must NOT advance for small newly eligible output", pass2.anchorAdvanced());
        assertEquals("t1", pass2.nextAnchorMessageId());
        // t1 已清理，t2 仍保留原文（零滑动窗口缓存抖动）
        // Verify replayAnchoredOnly never advances anchor or touches newer tool outputs
        ToolResultCleaner.CleaningResult replayedOnly = cleaner.replayAnchoredOnly(history, pass1.nextAnchorMessageId());
        assertTrue(replayedOnly.applied());
        assertFalse(replayedOnly.anchorAdvanced());
        assertEquals("t1", replayedOnly.nextAnchorMessageId());
        assertTrue(firstToolOutput(findById(replayedOnly.messages(), "t1")).resultJson().startsWith("[tool_result cleared;"));
        assertFalse(firstToolOutput(findById(replayedOnly.messages(), "t2")).resultJson().startsWith("[tool_result cleared;"));
    }

    @Test
    public void triggerRatioMatchesDefault65PercentThreshold() {
        ToolResultCleaner cleaner = new ToolResultCleaner(new CalibratedTokenMeter());
        assertFalse(cleaner.shouldTrigger(650, 1_000));
        assertTrue(cleaner.shouldTrigger(651, 1_000));
    }

    private static AgentMessage findById(List<AgentMessage> list, String id) {
        return list.stream().filter(m -> id.equals(m.id())).findFirst().orElseThrow();
    }

    private static ContentPart.ToolOutput firstToolOutput(AgentMessage msg) {
        return msg.parts().stream()
                .filter(p -> p instanceof ContentPart.ToolOutput)
                .map(p -> (ContentPart.ToolOutput) p)
                .findFirst()
                .orElseThrow();
    }

    private static AgentMessage userMsg(String id, String text) {
        return new AgentMessage(id, AgentMessage.Role.USER, List.of(new ContentPart.Text(text)),
                AgentMessage.Status.COMPLETE, "agent.test", null, AgentUsage.EMPTY, null, null, 1L, 1L);
    }

    private static AgentMessage assistantCall(String id, String callId, String toolName) {
        return new AgentMessage(id, AgentMessage.Role.ASSISTANT,
                List.of(new ContentPart.ToolInvocation(callId, toolName, "{}")),
                AgentMessage.Status.COMPLETE, "agent.test", null, AgentUsage.EMPTY, null,
                AgentMessage.FinishReason.TOOL_CALLS, 1L, 1L);
    }

    private static AgentMessage assistantText(String id, String text) {
        return new AgentMessage(id, AgentMessage.Role.ASSISTANT, List.of(new ContentPart.Text(text)),
                AgentMessage.Status.COMPLETE, "agent.test", null, AgentUsage.EMPTY, null,
                AgentMessage.FinishReason.STOP, 1L, 1L);
    }

    private static AgentMessage toolMsg(
            String id,
            String callId,
            String toolName,
            String json,
            String dataRefUri,
            boolean withImage) {
        List<ContentPart> parts = new ArrayList<>();
        parts.add(new ContentPart.ToolOutput(callId, toolName, json, false));
        if (dataRefUri != null) {
            parts.add(new ContentPart.DataRef(dataRefUri, "application/json", toolName));
        }
        if (withImage) {
            parts.add(new ContentPart.Image(new byte[]{1, 2, 3, 4}, "image/jpeg", 1L));
        }
        return new AgentMessage(id, AgentMessage.Role.TOOL, parts,
                AgentMessage.Status.COMPLETE, "agent.test", null, AgentUsage.EMPTY, null, null, 1L, 1L);
    }
}
