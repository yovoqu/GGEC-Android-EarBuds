package com.ggec.iot.domain.ai.agent;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.List;

public final class AgentToolPresentationTest {

    @Test
    public void multiTurnSummaryPreservesOrderedStepsAndAggregatedMediaAttachments() {
        ToolMediaAttachment frame1 = new ToolMediaAttachment(
                "img_turn_01", "image/jpeg", new byte[]{1, 2, 3, 4}, 4L, 100L);
        ToolMediaAttachment frame2 = new ToolMediaAttachment(
                "img_turn_02", "image/jpeg", new byte[]{5, 6, 7, 8}, 4L, 300L);

        AgentToolTraceView step1 = new AgentToolTraceView(
                "c1", "get_camera_image", "获取摄像头画面",
                AgentToolCategory.MEDIA_PERCEPTION, AgentToolTraceView.Origin.DEVICE,
                AgentToolTraceView.Status.COMPLETED,
                new AgentToolTraceView.Payload("{\"freshness_mode\":\"prefer_recent\"}", "{}", "已获取当前视野画面"),
                null,
                new AgentToolTraceView.Metrics(100L, 50L, 0),
                List.of(frame1));
        AgentToolTraceView step2 = new AgentToolTraceView(
                "c2", "pendant_get_device_info", "查询吊坠状态",
                AgentToolCategory.ENDPOINT_TELEMETRY, AgentToolTraceView.Origin.DEVICE,
                AgentToolTraceView.Status.COMPLETED,
                new AgentToolTraceView.Payload("{}", "{\"battery\":82}", "电量 82% · 未充电"),
                null,
                new AgentToolTraceView.Metrics(160L, 420L, 0));
        AgentToolTraceView step3 = new AgentToolTraceView(
                "c3", "save_image_to_album", "保存图片至相册",
                AgentToolCategory.PERSONAL_DATA, AgentToolTraceView.Origin.BUILTIN,
                AgentToolTraceView.Status.COMPLETED,
                new AgentToolTraceView.Payload("{\"image_ref_id\":\"img_turn_01\"}", "{}", "已保存至系统相册「GGEC」"),
                null,
                new AgentToolTraceView.Metrics(600L, 280L, 0),
                List.of(frame2));

        AgentToolPresentation.WorkflowSummary summary =
                AgentToolPresentation.summarize(List.of(step1, step2, step3));

        assertEquals(AgentToolTraceView.Status.COMPLETED, summary.status());
        assertEquals(3, summary.stepCount());
        assertEquals(3, summary.completedCount());
        assertEquals(0, summary.failedCount());
        assertEquals(750L, summary.totalDurationMs());
        assertNull(summary.primaryFailure());
        assertTrue(summary.isExpandable());
        assertFalse(summary.isActive());
        assertNull(summary.activeStep());
        assertNull(summary.activeStepTitle());
        assertEquals(-1, summary.runningStepIndex());

        assertEquals(3, summary.steps().size());
        assertEquals("c1", summary.steps().get(0).callId());
        assertEquals("c2", summary.steps().get(1).callId());
        assertEquals("c3", summary.steps().get(2).callId());

        assertEquals(2, summary.mediaAttachments().size());
        assertArrayEquals(new byte[]{1, 2, 3, 4}, summary.mediaAttachments().get(0).bytes());
        assertArrayEquals(new byte[]{5, 6, 7, 8}, summary.mediaAttachments().get(1).bytes());
        assertTrue(summary.hasRenderableMedia());
    }

    @Test
    public void activeStepDetectionTracksCurrentlyExecutingRoundDuringMultiTurnExecution() {
        ToolMediaAttachment frame1 = new ToolMediaAttachment(
                "img_turn_01", "image/jpeg", new byte[]{9, 8, 7}, 3L, 100L);
        AgentToolTraceView round1 = new AgentToolTraceView(
                "c1", "get_camera_image", "获取摄像头画面",
                AgentToolCategory.MEDIA_PERCEPTION, AgentToolTraceView.Origin.DEVICE,
                AgentToolTraceView.Status.COMPLETED,
                new AgentToolTraceView.Payload("{}", "{}", "已获取当前视野画面"),
                null,
                new AgentToolTraceView.Metrics(100L, 60L, 0),
                List.of(frame1));
        AgentToolTraceView round2 = new AgentToolTraceView(
                "c2", "save_image_to_album", "保存图片至相册",
                AgentToolCategory.PERSONAL_DATA, AgentToolTraceView.Origin.BUILTIN,
                AgentToolTraceView.Status.EXECUTING,
                new AgentToolTraceView.Payload("{\"image_ref_id\":\"img_turn_01\"}", null, null),
                null,
                new AgentToolTraceView.Metrics(170L, 0L, 0));

        AgentToolPresentation.WorkflowSummary summary =
                AgentToolPresentation.summarize(List.of(round1, round2));

        assertEquals(AgentToolTraceView.Status.EXECUTING, summary.status());
        assertTrue(summary.isActive());
        assertTrue(summary.isExpandable());
        assertEquals(2, summary.stepCount());
        assertEquals(1, summary.completedCount());
        assertEquals(1, summary.runningStepIndex());
        assertNotNull(summary.activeStep());
        assertEquals("c2", summary.activeStep().callId());
        assertEquals("保存图片至相册", summary.activeStepTitle());
        assertEquals(2, summary.steps().size());
        assertEquals(1, summary.mediaAttachments().size());
    }

    @Test
    public void mixedSuccessAndFailureRetainsFullStepHistoryAndPrimaryFailure() {
        ToolMediaAttachment frame1 = new ToolMediaAttachment(
                "img_turn_01", "image/jpeg", new byte[]{1, 3, 5}, 3L, 100L);
        AgentToolTraceView succeeded = new AgentToolTraceView(
                "c1", "get_camera_image", "获取摄像头画面",
                AgentToolCategory.MEDIA_PERCEPTION, AgentToolTraceView.Origin.DEVICE,
                AgentToolTraceView.Status.COMPLETED,
                new AgentToolTraceView.Payload("{}", "{}", "已获取当前视野画面"),
                null,
                new AgentToolTraceView.Metrics(100L, 45L, 0),
                List.of(frame1));
        AgentToolTraceView failed = new AgentToolTraceView(
                "c2", "pendant_get_device_info", "查询吊坠状态",
                AgentToolCategory.ENDPOINT_TELEMETRY, AgentToolTraceView.Origin.DEVICE,
                AgentToolTraceView.Status.FAILED,
                new AgentToolTraceView.Payload("{}", null, null),
                new AgentToolTraceView.Failure(AgentToolTraceView.FailureKind.CAMERA_COVERED, "CAMERA_COVERED"),
                new AgentToolTraceView.Metrics(150L, 120L, 0));
        AgentToolTraceView afterFailure = new AgentToolTraceView(
                "c3", "save_image_to_album", "保存图片至相册",
                AgentToolCategory.PERSONAL_DATA, AgentToolTraceView.Origin.BUILTIN,
                AgentToolTraceView.Status.COMPLETED,
                new AgentToolTraceView.Payload("{}", "{}", "已保存至系统相册「GGEC」"),
                null,
                new AgentToolTraceView.Metrics(280L, 90L, 0));

        AgentToolPresentation.WorkflowSummary summary =
                AgentToolPresentation.summarize(List.of(succeeded, failed, afterFailure));

        assertEquals(AgentToolTraceView.Status.FAILED, summary.status());
        assertFalse(summary.isActive());
        assertTrue(summary.isExpandable());
        assertEquals(3, summary.stepCount());
        assertEquals(2, summary.completedCount());
        assertEquals(1, summary.failedCount());
        assertEquals(255L, summary.totalDurationMs());
        assertNotNull(summary.primaryFailure());
        assertEquals(AgentToolTraceView.FailureKind.CAMERA_COVERED, summary.primaryFailure().kind());
        assertEquals(3, summary.steps().size());
        assertEquals(AgentToolTraceView.Status.COMPLETED, summary.steps().get(0).status());
        assertEquals(AgentToolTraceView.Status.FAILED, summary.steps().get(1).status());
        assertEquals(AgentToolTraceView.Status.COMPLETED, summary.steps().get(2).status());
        assertEquals(1, summary.mediaAttachments().size());
    }

    @Test
    public void legacySixAndSevenArgConstructorsDefaultStepsToEmptyAndNonExpandable() {
        AgentToolPresentation.WorkflowSummary sixArg = new AgentToolPresentation.WorkflowSummary(
                AgentToolTraceView.Status.COMPLETED, 2, 2, 0, 120L, null);
        assertTrue(sixArg.steps().isEmpty());
        assertFalse(sixArg.isExpandable());
        assertNull(sixArg.activeStep());
        assertEquals(-1, sixArg.runningStepIndex());

        ToolMediaAttachment photo = new ToolMediaAttachment("p1", "image/jpeg", new byte[]{42}, 1L, 10L);
        AgentToolPresentation.WorkflowSummary sevenArg = new AgentToolPresentation.WorkflowSummary(
                AgentToolTraceView.Status.COMPLETED, 1, 1, 0, 50L, null, List.of(photo));
        assertTrue(sevenArg.steps().isEmpty());
        assertFalse(sevenArg.isExpandable());
        assertEquals(1, sevenArg.mediaAttachments().size());
    }
}
