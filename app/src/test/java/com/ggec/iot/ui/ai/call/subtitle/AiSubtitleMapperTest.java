package com.ggec.iot.ui.ai.call.subtitle;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.domain.ai.agent.AgentToolAction;
import com.ggec.iot.domain.ai.agent.AgentToolCategory;
import com.ggec.iot.domain.ai.agent.AgentToolPresentation;
import com.ggec.iot.domain.ai.agent.AgentToolTraceView;
import com.ggec.iot.domain.ai.agent.AgentTurnView;
import com.ggec.iot.domain.ai.model.AiProcessDisplayMode;
import com.ggec.iot.domain.ai.model.AiRole;

import org.junit.Test;

import java.util.List;

public final class AiSubtitleMapperTest {

    @Test
    public void filtersEmptyTurnsAndDistinguishesUserMediaToolAndAssistant() {
        List<AgentTurnView> turns = List.of(
                new AgentTurnView("1", true, "   ", true, null, null),
                new AgentTurnView("2", true, "  你好世界  ", true, null, null),
                new AgentTurnView("3", false, " 正在思考 ", false, null, null),
                new AgentTurnView("4", AiRole.USER, true, "看看这是什么", true, new byte[]{1, 2, 3}, "image/jpeg"),
                new AgentTurnView("5", AiRole.TOOL, false, "", true, new byte[]{4, 5, 6}, "image/jpeg")
        );

        List<AiSubtitleItem> items = AiSubtitleMapper.fromAgentTurns(turns);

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
        assertTrue(items.get(3).hasImage());
        assertTrue(items.get(3).toolPresentation() instanceof AgentToolPresentation.MediaCapture);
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
    public void defaultModeCollapsesMultiRoundToolCallsIntoSingleWorkflowSummaryWhilePreservingPhotos() {
        AgentToolTraceView step1 = new AgentToolTraceView(
                "c_1", "ep__pendant__pendant_get_device_info", "pendant_get_device_info",
                AgentToolCategory.ENDPOINT_TELEMETRY, AgentToolTraceView.Origin.DEVICE,
                AgentToolTraceView.Status.COMPLETED,
                new AgentToolTraceView.Payload("{}", "{\"battery\":85}", "battery=85"),
                null,
                new AgentToolTraceView.Metrics(100L, 120L, 0));
        AgentToolTraceView step2 = new AgentToolTraceView(
                "c_2", "recall_memory", "recall_memory",
                AgentToolCategory.COGNITION_MEMORY, AgentToolTraceView.Origin.BUILTIN,
                AgentToolTraceView.Status.EXECUTING,
                new AgentToolTraceView.Payload("{\"query\":\"电量\"}", null, null),
                null,
                new AgentToolTraceView.Metrics(220L, 0L, 0));

        List<AgentTurnView> turns = List.of(
                new AgentTurnView("u_1", AiRole.USER, true, "查下吊坠状态和记忆", true, null, null, null),
                new AgentTurnView("t_1", AiRole.TOOL, false, "", true, null, null,
                        new AgentToolPresentation.WorkflowStep(step1)),
                new AgentTurnView("t_2", AiRole.TOOL, false, "", false, null, null,
                        new AgentToolPresentation.WorkflowStep(step2)),
                new AgentTurnView("t_photo", AiRole.TOOL, false, "", true,
                        new byte[]{1, 2, 3}, "image/jpeg",
                        new AgentToolPresentation.MediaCapture(new byte[]{1, 2, 3}, "image/jpeg"))
        );

        List<AiSubtitleItem> defaultItems = AiSubtitleMapper.fromAgentTurns(turns, AiProcessDisplayMode.DEFAULT);
        assertEquals(3, defaultItems.size());
        assertEquals(AiSubtitleItem.Speaker.USER, defaultItems.get(0).speaker());
        assertEquals("tool_summary:t_1", defaultItems.get(1).id());
        assertFalse(defaultItems.get(1).isFinal());
        assertTrue(defaultItems.get(1).toolPresentation() instanceof AgentToolPresentation.WorkflowSummary);
        AgentToolPresentation.WorkflowSummary summary =
                (AgentToolPresentation.WorkflowSummary) defaultItems.get(1).toolPresentation();
        assertEquals(AgentToolTraceView.Status.EXECUTING, summary.status());
        assertEquals(2, summary.stepCount());
        assertEquals(1, summary.completedCount());
        assertTrue(summary.isActive());

        assertTrue(defaultItems.get(2).toolPresentation() instanceof AgentToolPresentation.MediaCapture);
    }

    @Test
    public void detailedModePreservesEveryConcreteToolRound() {
        AgentToolTraceView step1 = new AgentToolTraceView(
                "c_1", "ep__pendant__pendant_get_device_info", "pendant_get_device_info",
                AgentToolCategory.ENDPOINT_TELEMETRY, AgentToolTraceView.Origin.DEVICE,
                AgentToolTraceView.Status.COMPLETED,
                new AgentToolTraceView.Payload("{}", "{\"battery\":85}", null),
                null,
                new AgentToolTraceView.Metrics(100L, 120L, 0));
        AgentToolTraceView step2 = new AgentToolTraceView(
                "c_2", "recall_memory", "recall_memory",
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
        assertEquals(AgentToolAction.PENDANT_DEVICE_INFO, first.trace().action());
        assertEquals(AgentToolAction.MEMORY_RECALL, second.trace().action());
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
}
