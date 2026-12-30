package com.ggec.iot.ui.ai.call.subtitle;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.domain.ai.agent.AgentToolCategory;
import com.ggec.iot.domain.ai.agent.AgentToolPresentation;
import com.ggec.iot.domain.ai.agent.AgentToolTraceView;
import com.ggec.iot.domain.ai.agent.AgentTurnView;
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
    public void preservesWorkflowStepToolTurnWithoutTextOrImage() {
        AgentToolTraceView trace = new AgentToolTraceView(
                "c_1", "ep__pendant__pendant_get_device_info", "pendant_get_device_info",
                AgentToolCategory.ENDPOINT_TELEMETRY, AgentToolTraceView.Origin.DEVICE,
                AgentToolTraceView.Status.EXECUTING,
                new AgentToolTraceView.Payload("{}", null, null),
                null,
                new AgentToolTraceView.Metrics(100L, 0L, 0));
        AgentToolPresentation presentation = new AgentToolPresentation.WorkflowStep(trace);
        AgentTurnView turn = new AgentTurnView("t_1", AiRole.TOOL, false, "", false, null, null, presentation);
        List<AiSubtitleItem> items = AiSubtitleMapper.fromAgentTurns(List.of(turn));
        assertEquals(1, items.size());
        assertEquals(AiSubtitleItem.Speaker.TOOL, items.get(0).speaker());
        assertTrue(items.get(0).toolPresentation() instanceof AgentToolPresentation.WorkflowStep);
        assertEquals(presentation, items.get(0).toolPresentation());
    }
}
