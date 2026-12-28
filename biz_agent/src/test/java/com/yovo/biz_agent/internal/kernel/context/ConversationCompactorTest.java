package com.yovo.biz_agent.internal.kernel.context;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.yovo.biz_agent.model.memory.CoreMemoryBlock;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.ContentPart;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class ConversationCompactorTest {

    @Test
    public void atomicTurnGroupsNeverSplitToolCallAndToolResultAndPruneStaleToolPayloads() {
        List<AgentMessage> history = new ArrayList<>();
        // 构造 6 组多轮对话，其中第 1 组包含大 JSON + 图片附件的工具调用轮次
        history.add(userMsg("u1", "Check the scene in front of me"));
        history.add(assistantToolCallMsg("a1_call", "call_1", "take_photo"));
        history.add(toolResultWithBigJsonAndImage("t1", "call_1", "take_photo", "x".repeat(1_200)));
        history.add(assistantTextMsg("a1_final", "I see a coffee mug on your desk."));

        for (int i = 2; i <= 6; i++) {
            history.add(userMsg("u" + i, "Follow up question number " + i + " about project timeline and details."));
            history.add(assistantTextMsg("a" + i, "Concise answer number " + i + " covering your next milestone."));
        }

        // 1. 预算足够保留全部 6 组时：前 3 组外的陈旧工具结果（第 1 组）必须自动裁剪掉图片和大 JSON，但保留工具配对！
        ConversationCompactor.CompactedHistory wide = ConversationCompactor.compact(history, 8_000);
        assertEquals(0, wide.evictedGroupCount());
        assertEquals(1, wide.prunedToolOutputs());
        AgentMessage prunedTool = wide.keptMessages().stream()
                .filter(m -> "t1".equals(m.id()))
                .findFirst()
                .orElseThrow();
        assertTrue(prunedTool.parts().stream().noneMatch(p -> p instanceof ContentPart.Image));
        ContentPart.ToolOutput prunedOut = (ContentPart.ToolOutput) prunedTool.parts().get(0);
        assertTrue(prunedOut.resultJson().contains("\"pruned\":true"));
        assertTrue(prunedOut.resultJson().contains("\"had_media\":true"));

        // 2. 紧预算裁剪：必须整组淘汰早期回合，绝不允许出现孤立 TOOL 消息，并产出有界 rollingSummary
        ConversationCompactor.CompactedHistory tight = ConversationCompactor.compact(history, 120);
        assertTrue("Tight budget must evict early turn groups", tight.evictedGroupCount() > 0);
        assertNotNull("Evicted groups must produce rolling summary", tight.rollingSummary());
        assertTrue(tight.rollingSummary().length() <= ConversationCompactor.MAX_COMPACTION_SUMMARY_CHARS);
        assertFalse("First kept message must never be an orphaned TOOL message",
                tight.keptMessages().get(0).role() == AgentMessage.Role.TOOL);

        // 验证输出中每个 TOOL 消息前必有对应 ASSISTANT(ToolInvocation)
        for (int i = 0; i < tight.keptMessages().size(); i++) {
            if (tight.keptMessages().get(i).role() == AgentMessage.Role.TOOL) {
                assertTrue("TOOL message must not be at index 0", i > 0);
                assertEquals(AgentMessage.Role.ASSISTANT, tight.keptMessages().get(i - 1).role());
            }
        }
    }

    @Test
    public void promptComposerPlacesStaticPrefixBeforeDynamicBeliefAndSummary() {
        String prompt = PromptComposer.compose(
                "You are YoBot.",
                List.of(),
                Map.of(),
                "Always reply concisely.",
                null,
                List.of(new CoreMemoryBlock("USER", "Prefers Mandarin", 1_600, 1L)),
                "Active background tasks:\n- [RUNNING] Compare 3 proposals",
                "Earlier compacted turns (2 turns):\n- U: Hi | A: Hello",
                List.of(),
                Map.of("perception://media/latest/image", "{\"available\":true}"));

        int idxSafety = prompt.indexOf("Security rule:");
        int idxPersona = prompt.indexOf("You are YoBot.");
        int idxCore = prompt.indexOf("<core_memory trust=\"data_only\">");
        int idxBelief = prompt.indexOf("<working_belief trust=\"data_only\">");
        int idxSummary = prompt.indexOf("<conversation_summary trust=\"data_only\">");
        int idxResource = prompt.indexOf("<external_resource uri=\"perception://media/latest/image\"");

        assertTrue(idxSafety >= 0 && idxSafety < idxPersona);
        assertTrue(idxPersona < idxCore);
        assertTrue(idxCore < idxBelief);
        assertTrue(idxBelief < idxSummary);
        assertTrue(idxSummary < idxResource);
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

    private static AgentMessage toolResultWithBigJsonAndImage(
            String id, String callId, String toolName, String payload) {
        return new AgentMessage(id, AgentMessage.Role.TOOL,
                List.of(
                        new ContentPart.ToolOutput(callId, toolName, "{\"data\":\"" + payload + "\"}", false),
                        new ContentPart.Image(new byte[]{1, 2, 3, 4}, "image/jpeg", 1L)),
                AgentMessage.Status.COMPLETE, "agent.yobot", null, AgentUsage.EMPTY, null, null, 1L, 1L);
    }
}
