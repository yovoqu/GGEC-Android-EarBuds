package com.ggec.iot.ui.ai.call.subtitle;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.domain.ai.agent.AgentToolCategory;
import com.ggec.iot.domain.ai.agent.AgentToolPresentation;
import com.ggec.iot.domain.ai.agent.AgentToolTraceView;
import com.ggec.iot.domain.ai.agent.AgentTurnView;
import com.ggec.iot.domain.ai.agent.ToolMediaAttachment;
import com.ggec.iot.domain.ai.model.AiMessageOrigin;
import com.ggec.iot.domain.ai.model.AiProcessDisplayMode;
import com.ggec.iot.domain.ai.model.AiRole;

import org.junit.Test;

import java.util.List;

public final class AiSubtitleMapperTest {

    @Test
    public void filtersEmptyTurnsAndDistinguishesUserToolWithPhotoAndAssistant() {
        ToolMediaAttachment photo = new ToolMediaAttachment("img_1", "image/jpeg", new byte[]{4, 5, 6}, 3L, 100L);
        AgentToolTraceView photoTrace = new AgentToolTraceView(
                "c_photo", "ep__pendant__pendant_take_photo", "拍摄照片",
                AgentToolCategory.MEDIA_PERCEPTION, AgentToolTraceView.Origin.DEVICE,
                AgentToolTraceView.Status.COMPLETED,
                new AgentToolTraceView.Payload("{}", "{\"ok\":true}", "已拍摄照片"),
                null,
                new AgentToolTraceView.Metrics(100L, 45L, 0),
                List.of(photo));

        List<AgentTurnView> turns = List.of(
                new AgentTurnView("1", true, "   ", true, null, null),
                new AgentTurnView("2", true, "  你好世界  ", true, null, null),
                new AgentTurnView("3", false, " 正在思考 ", false, null, null),
                new AgentTurnView("4", AiRole.USER, true, "看看这是什么", true, new byte[]{1, 2, 3}, "image/jpeg"),
                new AgentTurnView("5", AiRole.TOOL, false, "", true, null, null,
                        new AgentToolPresentation.WorkflowStep(photoTrace))
        );

        List<AiSubtitleItem> items = AiSubtitleMapper.fromAgentTurns(turns, AiProcessDisplayMode.DEFAULT);

        assertEquals(4, items.size());
        assertEquals(AiSubtitleItem.Speaker.USER, items.get(0).speaker());
        assertEquals("你好世界", items.get(0).text());
        assertTrue(items.get(0).isFinal());

        assertEquals(AiSubtitleItem.Speaker.AI, items.get(1).speaker());
        assertEquals("正在思考 ", items.get(1).text());
        assertFalse(items.get(1).isFinal());

        assertEquals(AiSubtitleItem.Speaker.USER, items.get(2).speaker());
        assertTrue(items.get(2).isUser());
        assertFalse(items.get(2).isTool());
        assertTrue(items.get(2).hasImage());
        assertEquals("看看这是什么", items.get(2).text());
        assertEquals("image/jpeg", items.get(2).imageMimeType());

        assertEquals(AiSubtitleItem.Speaker.TOOL, items.get(3).speaker());
        assertTrue(items.get(3).isTool());
        assertFalse(items.get(3).isUser());
        assertTrue(items.get(3).toolPresentation() instanceof AgentToolPresentation.WorkflowSummary);
        AgentToolPresentation.WorkflowSummary summary =
                (AgentToolPresentation.WorkflowSummary) items.get(3).toolPresentation();
        assertEquals(1, summary.mediaAttachments().size());
        assertArrayEquals(new byte[]{4, 5, 6}, summary.mediaAttachments().get(0).bytes());
    }

    @Test
    public void imageItemsUseValueEqualityAcrossDefensiveClones() {
        AgentTurnView turnA = new AgentTurnView("u1", AiRole.USER, true, "hi", true, new byte[]{7, 8, 9}, "image/jpeg");
        AgentTurnView turnB = new AgentTurnView("u1", AiRole.USER, true, "hi", true, new byte[]{7, 8, 9}, "image/jpeg");
        assertEquals(turnA, turnB);
        assertEquals(turnA.hashCode(), turnB.hashCode());

        List<AiSubtitleItem> mappedA = AiSubtitleMapper.fromAgentTurns(List.of(turnA));
        List<AiSubtitleItem> mappedB = AiSubtitleMapper.fromAgentTurns(List.of(turnB));
        assertEquals(mappedA, mappedB);
        assertEquals(mappedA.hashCode(), mappedB.hashCode());
    }

    @Test
    public void defaultModeCollapsesMultiRoundToolCallsIncludingPhotosIntoSingleWorkflowSummary() {
        ToolMediaAttachment photo = new ToolMediaAttachment("p_1", "image/jpeg", new byte[]{1, 2, 3}, 3L, 250L);
        AgentToolTraceView step1 = new AgentToolTraceView(
                "c_1", "ep__pendant__pendant_get_device_info", "查询吊坠状态",
                AgentToolCategory.ENDPOINT_TELEMETRY, AgentToolTraceView.Origin.DEVICE,
                AgentToolTraceView.Status.COMPLETED,
                new AgentToolTraceView.Payload("{}", "{\"battery\":85}", "battery=85"),
                null,
                new AgentToolTraceView.Metrics(100L, 120L, 0));
        AgentToolTraceView step2 = new AgentToolTraceView(
                "c_photo", "ep__pendant__pendant_take_photo", "拍摄照片",
                AgentToolCategory.MEDIA_PERCEPTION, AgentToolTraceView.Origin.DEVICE,
                AgentToolTraceView.Status.COMPLETED,
                new AgentToolTraceView.Payload("{}", "{\"ok\":true}", "已拍摄照片"),
                null,
                new AgentToolTraceView.Metrics(220L, 60L, 0),
                List.of(photo));
        AgentToolTraceView step3 = new AgentToolTraceView(
                "c_2", "recall_memory", "检索长期记忆",
                AgentToolCategory.COGNITION_MEMORY, AgentToolTraceView.Origin.BUILTIN,
                AgentToolTraceView.Status.EXECUTING,
                new AgentToolTraceView.Payload("{\"query\":\"电量\"}", null, null),
                null,
                new AgentToolTraceView.Metrics(280L, 0L, 0));

        List<AgentTurnView> turns = List.of(
                new AgentTurnView("u_1", AiRole.USER, true, "查下吊坠状态并拍照", true, null, null, null),
                new AgentTurnView("t_1", AiRole.TOOL, false, "", true, null, null,
                        new AgentToolPresentation.WorkflowStep(step1)),
                new AgentTurnView("t_photo", AiRole.TOOL, false, "", true, null, null,
                        new AgentToolPresentation.WorkflowStep(step2)),
                new AgentTurnView("t_2", AiRole.TOOL, false, "", false, null, null,
                        new AgentToolPresentation.WorkflowStep(step3))
        );

        List<AiSubtitleItem> defaultItems = AiSubtitleMapper.fromAgentTurns(turns, AiProcessDisplayMode.DEFAULT);
        assertEquals(2, defaultItems.size());
        assertEquals(AiSubtitleItem.Speaker.USER, defaultItems.get(0).speaker());
        assertEquals("tool_summary:t_1", defaultItems.get(1).id());
        assertFalse(defaultItems.get(1).isFinal());
        assertTrue(defaultItems.get(1).toolPresentation() instanceof AgentToolPresentation.WorkflowSummary);
        AgentToolPresentation.WorkflowSummary summary =
                (AgentToolPresentation.WorkflowSummary) defaultItems.get(1).toolPresentation();
        assertEquals(AgentToolTraceView.Status.EXECUTING, summary.status());
        assertEquals(3, summary.stepCount());
        assertEquals(2, summary.completedCount());
        assertTrue(summary.isActive());
        assertEquals(1, summary.mediaAttachments().size());
        assertArrayEquals(new byte[]{1, 2, 3}, summary.mediaAttachments().get(0).bytes());
    }

    @Test
    public void detailedModePreservesEveryConcreteToolRound() {
        AgentToolTraceView step1 = new AgentToolTraceView(
                "c_1", "ep__pendant__pendant_get_device_info", "查询吊坠状态",
                AgentToolCategory.ENDPOINT_TELEMETRY, AgentToolTraceView.Origin.DEVICE,
                AgentToolTraceView.Status.COMPLETED,
                new AgentToolTraceView.Payload("{}", "{\"battery\":85}", null),
                null,
                new AgentToolTraceView.Metrics(100L, 120L, 0));
        AgentToolTraceView step2 = new AgentToolTraceView(
                "c_2", "recall_memory", "检索长期记忆",
                AgentToolCategory.COGNITION_MEMORY, AgentToolTraceView.Origin.BUILTIN,
                AgentToolTraceView.Status.FAILED,
                new AgentToolTraceView.Payload("{}", null, null),
                new AgentToolTraceView.Failure(AgentToolTraceView.FailureKind.TIMEOUT, "TIMEOUT"),
                new AgentToolTraceView.Metrics(220L, 5000L, 0));

        List<AgentTurnView> turns = List.of(
                new AgentTurnView("t_1", AiRole.TOOL, false, "", true, null, null,
                        new AgentToolPresentation.WorkflowStep(step1)),
                new AgentTurnView("t_2", AiRole.TOOL, false, "", true, null, null,
                        new AgentToolPresentation.WorkflowStep(step2))
        );

        List<AiSubtitleItem> detailedItems = AiSubtitleMapper.fromAgentTurns(turns, AiProcessDisplayMode.DETAILED);
        assertEquals(2, detailedItems.size());
        AgentToolPresentation.WorkflowStep first =
                (AgentToolPresentation.WorkflowStep) detailedItems.get(0).toolPresentation();
        AgentToolPresentation.WorkflowStep second =
                (AgentToolPresentation.WorkflowStep) detailedItems.get(1).toolPresentation();
        assertNotNull(first);
        assertNotNull(second);
        assertEquals("查询吊坠状态", first.trace().displayName());
        assertEquals("检索长期记忆", second.trace().displayName());
        assertEquals(AgentToolTraceView.FailureKind.TIMEOUT, second.trace().failure().kind());

        List<AiSubtitleItem> defaultItems = AiSubtitleMapper.fromAgentTurns(turns, AiProcessDisplayMode.DEFAULT);
        assertEquals(1, defaultItems.size());
        AgentToolPresentation.WorkflowSummary summary =
                (AgentToolPresentation.WorkflowSummary) defaultItems.get(0).toolPresentation();
        assertEquals(AgentToolTraceView.Status.FAILED, summary.status());
        assertEquals(2, summary.stepCount());
        assertEquals(1, summary.failedCount());
        assertEquals(AgentToolTraceView.FailureKind.TIMEOUT, summary.primaryFailure().kind());
    }

    @Test
    public void preservesMessageOriginAndDefensiveClonesImageBytes() {
        byte[] triggerImg = new byte[]{12, 34, 56};
        AgentTurnView proactive = new AgentTurnView(
                "p1", AiRole.ASSISTANT, false, "注意前方门框", true,
                triggerImg, "image/jpeg", null, AiMessageOrigin.PROACTIVE_COMPANION);
        AgentTurnView insight = new AgentTurnView(
                "s1", AiRole.ASSISTANT, false, "慢脑深度分析已完成", true,
                null, null, null, AiMessageOrigin.SYSTEM2_INSIGHT);

        List<AiSubtitleItem> items = AiSubtitleMapper.fromAgentTurns(
                List.of(proactive, insight), AiProcessDisplayMode.DEFAULT);
        assertEquals(2, items.size());

        AiSubtitleItem proactiveItem = items.get(0);
        assertEquals(AiSubtitleItem.Speaker.AI, proactiveItem.speaker());
        assertEquals(AiMessageOrigin.PROACTIVE_COMPANION, proactiveItem.origin());
        byte[] copy1 = proactiveItem.imageBytes();
        assertArrayEquals(new byte[]{12, 34, 56}, copy1);
        copy1[0] = 99;
        byte[] copy2 = proactiveItem.imageBytes();
        assertNotSame(copy1, copy2);
        assertArrayEquals("Mutating returned imageBytes must not mutate AiSubtitleItem",
                new byte[]{12, 34, 56}, copy2);

        AiSubtitleItem conversationSame = new AiSubtitleItem(
                "p1", AiSubtitleItem.Speaker.AI, "注意前方门框", true,
                new byte[]{12, 34, 56}, "image/jpeg", null, AiMessageOrigin.CONVERSATION);
        assertNotEquals("Origin must participate in AiSubtitleItem equality", proactiveItem, conversationSame);

        AiSubtitleItem insightItem = items.get(1);
        assertEquals(AiSubtitleItem.Speaker.AI, insightItem.speaker());
        assertEquals(AiMessageOrigin.SYSTEM2_INSIGHT, insightItem.origin());
    }
}
