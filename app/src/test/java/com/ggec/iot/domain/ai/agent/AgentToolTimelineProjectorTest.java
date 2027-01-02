package com.ggec.iot.domain.ai.agent;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.domain.ai.model.AiProcessDisplayMode;
import com.ggec.iot.domain.ai.model.AiRole;

import org.junit.Test;

import java.util.List;

public final class AgentToolTimelineProjectorTest {

    @Test
    public void defaultFoldsMixedTelemetryPhotoTelemetryIntoSingleSummaryWithPhotoAndDetailedPreservesAllThree() {
        ToolMediaAttachment photo = new ToolMediaAttachment(
                "m2:img:0", "image/jpeg", new byte[]{11, 22, 33, 44}, 4L, 200L);
        AgentToolTraceView step1 = new AgentToolTraceView(
                "c1", "ep__pendant__pendant_get_device_info", "查询吊坠状态",
                AgentToolCategory.ENDPOINT_TELEMETRY, AgentToolTraceView.Origin.DEVICE,
                AgentToolTraceView.Status.COMPLETED,
                new AgentToolTraceView.Payload("{}", "{\"battery\":80}", "battery=80"),
                null,
                new AgentToolTraceView.Metrics(100L, 40L, 0));
        AgentToolTraceView step2 = new AgentToolTraceView(
                "c2", "ep__pendant__pendant_take_photo", "拍摄照片",
                AgentToolCategory.MEDIA_PERCEPTION, AgentToolTraceView.Origin.DEVICE,
                AgentToolTraceView.Status.COMPLETED,
                new AgentToolTraceView.Payload("{}", "{\"ok\":true}", "已拍摄照片"),
                null,
                new AgentToolTraceView.Metrics(140L, 90L, 0),
                List.of(photo));
        AgentToolTraceView step3 = new AgentToolTraceView(
                "c3", "ep__hs__hs_get_battery", "查询耳机电量",
                AgentToolCategory.ENDPOINT_TELEMETRY, AgentToolTraceView.Origin.DEVICE,
                AgentToolTraceView.Status.COMPLETED,
                new AgentToolTraceView.Payload("{}", "{\"left\":95}", "left=95"),
                null,
                new AgentToolTraceView.Metrics(230L, 30L, 0));

        List<AgentTurnView> turns = List.of(
                new AgentTurnView("u1", AiRole.USER, true, "看看状态并拍照", true, null, null, null),
                new AgentTurnView("t1", AiRole.TOOL, false, "", true, null, null,
                        new AgentToolPresentation.WorkflowStep(step1)),
                new AgentTurnView("t2", AiRole.TOOL, false, "", true, null, null,
                        new AgentToolPresentation.WorkflowStep(step2)),
                new AgentTurnView("t3", AiRole.TOOL, false, "", true, null, null,
                        new AgentToolPresentation.WorkflowStep(step3)),
                new AgentTurnView("a1", AiRole.ASSISTANT, false, "已完成", true, null, null, null));

        List<AgentTurnView> defaultProjected = projectTurns(turns, AiProcessDisplayMode.DEFAULT);
        assertEquals(3, defaultProjected.size());
        assertEquals("u1", defaultProjected.get(0).id());
        assertEquals(AgentToolTimelineProjector.TOOL_SUMMARY_ID_PREFIX + "t1", defaultProjected.get(1).id());
        assertTrue(defaultProjected.get(1).toolPresentation() instanceof AgentToolPresentation.WorkflowSummary);
        AgentToolPresentation.WorkflowSummary summary =
                (AgentToolPresentation.WorkflowSummary) defaultProjected.get(1).toolPresentation();
        assertEquals(AgentToolTraceView.Status.COMPLETED, summary.status());
        assertEquals(3, summary.stepCount());
        assertEquals(3, summary.completedCount());
        assertEquals(160L, summary.totalDurationMs());
        assertEquals(3, summary.steps().size());
        assertTrue(summary.isExpandable());
        assertEquals("c1", summary.steps().get(0).callId());
        assertEquals("c2", summary.steps().get(1).callId());
        assertEquals("c3", summary.steps().get(2).callId());
        assertEquals(1, summary.mediaAttachments().size());
        assertArrayEquals(new byte[]{11, 22, 33, 44}, summary.mediaAttachments().get(0).bytes());
        assertEquals("a1", defaultProjected.get(2).id());

        List<AgentTurnView> detailedProjected = projectTurns(turns, AiProcessDisplayMode.DETAILED);
        assertEquals(5, detailedProjected.size());
        AgentToolPresentation.WorkflowStep p1 =
                (AgentToolPresentation.WorkflowStep) detailedProjected.get(1).toolPresentation();
        AgentToolPresentation.WorkflowStep p2 =
                (AgentToolPresentation.WorkflowStep) detailedProjected.get(2).toolPresentation();
        AgentToolPresentation.WorkflowStep p3 =
                (AgentToolPresentation.WorkflowStep) detailedProjected.get(3).toolPresentation();
        assertTrue(p1.mediaAttachments().isEmpty());
        assertEquals(1, p2.mediaAttachments().size());
        assertArrayEquals(new byte[]{11, 22, 33, 44}, p2.mediaAttachments().get(0).bytes());
        assertTrue(p3.mediaAttachments().isEmpty());
    }

    @Test
    public void reloadedHistoricalPhotoWithoutBytesIsPreservedInsteadOfErased() {
        ToolMediaAttachment metadataOnly = new ToolMediaAttachment(
                "inline://image/500", "image/jpeg", null, 88210L, 500L);
        AgentToolTraceView historicalPhoto = new AgentToolTraceView(
                "c_hist", "ep__pendant__pendant_take_photo", "拍摄照片",
                AgentToolCategory.MEDIA_PERCEPTION, AgentToolTraceView.Origin.DEVICE,
                AgentToolTraceView.Status.COMPLETED,
                new AgentToolTraceView.Payload("{}", "{\"ok\":true}", "已拍摄照片"),
                null,
                new AgentToolTraceView.Metrics(500L, 75L, 0),
                List.of(metadataOnly));

        AgentToolPresentation created = AgentToolPresentation.from(historicalPhoto);
        assertTrue(created instanceof AgentToolPresentation.WorkflowStep);
        assertFalse(created.hasRenderableMedia());
        assertEquals(1, created.mediaAttachments().size());
        assertEquals(88210L, created.mediaAttachments().get(0).sizeBytes());

        List<AgentTurnView> turns = List.of(
                new AgentTurnView("t_hist", AiRole.TOOL, false, "", true, null, null, created));

        List<AgentTurnView> defaultProjected = projectTurns(turns, AiProcessDisplayMode.DEFAULT);
        assertEquals(1, defaultProjected.size());
        AgentToolPresentation.WorkflowSummary summary =
                (AgentToolPresentation.WorkflowSummary) defaultProjected.get(0).toolPresentation();
        assertEquals(1, summary.stepCount());
        assertEquals(1, summary.mediaAttachments().size());
        assertFalse(summary.hasRenderableMedia());

        List<AgentTurnView> detailedProjected = projectTurns(turns, AiProcessDisplayMode.DETAILED);
        assertEquals(1, detailedProjected.size());
        AgentToolPresentation.WorkflowStep step =
                (AgentToolPresentation.WorkflowStep) detailedProjected.get(0).toolPresentation();
        assertEquals("拍摄照片", step.trace().displayName());
        assertEquals(1, step.mediaAttachments().size());
        assertFalse(step.mediaAttachments().get(0).hasBytes());
    }

    private static List<AgentTurnView> projectTurns(
            List<AgentTurnView> turns,
            AiProcessDisplayMode mode) {
        return AgentToolTimelineProjector.project(
                turns,
                mode,
                AgentTurnView::id,
                turn -> turn.role() == AiRole.TOOL ? turn.toolPresentation() : null,
                (turn, index) -> turn,
                (summaryId, summary) -> new AgentTurnView(
                        summaryId, AiRole.TOOL, false, "", !summary.isActive(), null, null, summary));
    }
}
