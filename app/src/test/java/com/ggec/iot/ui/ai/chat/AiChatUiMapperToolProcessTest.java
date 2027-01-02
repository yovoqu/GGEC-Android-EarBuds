package com.ggec.iot.ui.ai.chat;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.domain.ai.agent.AgentActivityView;
import com.ggec.iot.domain.ai.agent.AgentDualBrainView;
import com.ggec.iot.domain.ai.agent.AgentTextView;
import com.ggec.iot.domain.ai.agent.AgentToolCategory;
import com.ggec.iot.domain.ai.agent.AgentToolPresentation;
import com.ggec.iot.domain.ai.agent.AgentToolTraceView;
import com.ggec.iot.domain.ai.agent.ToolMediaAttachment;
import com.ggec.iot.domain.ai.model.AiChatPreferences;
import com.ggec.iot.domain.ai.model.AiConversation;
import com.ggec.iot.domain.ai.model.AiFinishReason;
import com.ggec.iot.domain.ai.model.AiMessage;
import com.ggec.iot.domain.ai.model.AiMessageStatus;
import com.ggec.iot.domain.ai.model.AiProcessDisplayMode;
import com.ggec.iot.domain.ai.model.AiRole;

import org.junit.Test;

import java.util.List;
import java.util.Map;

public final class AiChatUiMapperToolProcessTest {

    @Test
    public void defaultModeSummarizesMultiRoundToolsWithPhotosAndDetailedModeShowsEachConcreteRound() {
        ToolMediaAttachment photo = new ToolMediaAttachment("photo_1", "image/jpeg", new byte[]{10, 20, 30}, 3L, 120L);
        AgentToolTraceView step1 = new AgentToolTraceView(
                "c1", "ep__pendant__pendant_get_device_info", "查询吊坠状态",
                AgentToolCategory.ENDPOINT_TELEMETRY, AgentToolTraceView.Origin.DEVICE,
                AgentToolTraceView.Status.COMPLETED,
                new AgentToolTraceView.Payload("{}", "{\"battery\":85}", "battery=85"),
                null,
                new AgentToolTraceView.Metrics(10L, 100L, 0));
        AgentToolTraceView step2 = new AgentToolTraceView(
                "c2", "ep__pendant__pendant_take_photo", "拍摄照片",
                AgentToolCategory.MEDIA_PERCEPTION, AgentToolTraceView.Origin.DEVICE,
                AgentToolTraceView.Status.COMPLETED,
                new AgentToolTraceView.Payload("{}", "{\"ok\":true}", "已拍摄照片"),
                null,
                new AgentToolTraceView.Metrics(110L, 80L, 0),
                List.of(photo));

        List<AiMessage> messages = List.of(
                new AiMessage("u1", AiRole.USER, "看看吊坠状态并拍照", null, AiMessageStatus.COMPLETE,
                        null, AiFinishReason.STOP, null, 1L, 0L, null, null, null, null),
                new AiMessage("t1", AiRole.TOOL, "", null, AiMessageStatus.COMPLETE,
                        null, AiFinishReason.STOP, null, 2L, 100L, null, null, null,
                        new AgentToolPresentation.WorkflowStep(step1)),
                new AiMessage("t2", AiRole.TOOL, "", null, AiMessageStatus.COMPLETE,
                        null, AiFinishReason.STOP, null, 3L, 80L, null, null, null,
                        new AgentToolPresentation.WorkflowStep(step2)),
                new AiMessage("a1", AiRole.ASSISTANT, "吊坠电量 85%，拍到了水杯", null, AiMessageStatus.COMPLETE,
                        null, AiFinishReason.STOP, "Qwen", 4L, 200L, null, null, null, null)
        );
        AiConversation conversation = new AiConversation("conv_1", "状态与拍照", 1L, 4L, messages);
        AgentDualBrainView emptyDualBrain = new AgentDualBrainView(List.of(), List.of());

        AiChatUiMapper mapper = new AiChatUiMapper();

        AgentTextView defaultState = new AgentTextView(
                true, conversation, null, AgentTextView.Readiness.READY,
                false, false, true,
                AiChatPreferences.DEFAULT.withProcessDisplayMode(AiProcessDisplayMode.DEFAULT),
                1, AgentActivityView.IDLE, emptyDualBrain);
        AiChatUiState defaultUi = mapper.map(defaultState, Map.of());
        assertEquals(3, defaultUi.messages().size());
        assertTrue(defaultUi.messages().get(0).canDelete());
        assertFalse("WorkflowSummary tool card must disable delete", defaultUi.messages().get(1).canDelete());
        assertTrue(defaultUi.messages().get(2).canDelete());
        assertEquals("", defaultUi.messages().get(1).modelLabel());
        assertTrue(defaultUi.messages().get(1).toolPresentation() instanceof AgentToolPresentation.WorkflowSummary);
        AgentToolPresentation.WorkflowSummary summary =
                (AgentToolPresentation.WorkflowSummary) defaultUi.messages().get(1).toolPresentation();
        assertEquals(AgentToolTraceView.Status.COMPLETED, summary.status());
        assertEquals(2, summary.stepCount());
        assertEquals(180L, summary.totalDurationMs());
        assertEquals(1, summary.mediaAttachments().size());
        assertArrayEquals(new byte[]{10, 20, 30}, summary.mediaAttachments().get(0).bytes());

        AgentTextView detailedState = new AgentTextView(
                true, conversation, null, AgentTextView.Readiness.READY,
                false, false, true,
                AiChatPreferences.DEFAULT.withProcessDisplayMode(AiProcessDisplayMode.DETAILED),
                1, AgentActivityView.IDLE, emptyDualBrain);
        AiChatUiState detailedUi = mapper.map(detailedState, Map.of());
        assertEquals(4, detailedUi.messages().size());
        assertTrue(detailedUi.messages().get(0).canDelete());
        assertFalse("WorkflowStep tool card must disable delete", detailedUi.messages().get(1).canDelete());
        assertFalse("WorkflowStep tool card must disable delete", detailedUi.messages().get(2).canDelete());
        assertTrue(detailedUi.messages().get(3).canDelete());
        assertEquals("", detailedUi.messages().get(1).modelLabel());
        AgentToolPresentation.WorkflowStep first =
                (AgentToolPresentation.WorkflowStep) detailedUi.messages().get(1).toolPresentation();
        AgentToolPresentation.WorkflowStep second =
                (AgentToolPresentation.WorkflowStep) detailedUi.messages().get(2).toolPresentation();
        assertEquals("查询吊坠状态", first.trace().displayName());
        assertTrue(first.mediaAttachments().isEmpty());
        assertEquals("拍摄照片", second.trace().displayName());
        assertEquals(1, second.mediaAttachments().size());
        assertArrayEquals(new byte[]{10, 20, 30}, second.mediaAttachments().get(0).bytes());
    }

    @Test
    public void liveMultiTurnToolsProjectActiveStreamingSummaryAndDetailedActiveStep() {
        ToolMediaAttachment photo = new ToolMediaAttachment("photo_1", "image/jpeg", new byte[]{1, 2, 3}, 3L, 120L);
        AgentToolTraceView completedRound1 = new AgentToolTraceView(
                "c1", "get_camera_image", "获取摄像头画面",
                AgentToolCategory.MEDIA_PERCEPTION, AgentToolTraceView.Origin.DEVICE,
                AgentToolTraceView.Status.COMPLETED,
                new AgentToolTraceView.Payload("{}", "{\"ok\":true}", "已获取当前视野画面"),
                null,
                new AgentToolTraceView.Metrics(10L, 60L, 0),
                List.of(photo));
        AgentToolTraceView runningRound2 = new AgentToolTraceView(
                "c2", "save_image_to_album", "保存图片至相册",
                AgentToolCategory.PERSONAL_DATA, AgentToolTraceView.Origin.BUILTIN,
                AgentToolTraceView.Status.EXECUTING,
                new AgentToolTraceView.Payload("{}", null, null),
                null,
                new AgentToolTraceView.Metrics(80L, 0L, 0));

        List<AiMessage> messages = List.of(
                new AiMessage("u1", AiRole.USER, "拍张照并保存", null, AiMessageStatus.COMPLETE,
                        null, AiFinishReason.STOP, null, 1L, 0L, null, null, null, null),
                new AiMessage("t1", AiRole.TOOL, "", null, AiMessageStatus.COMPLETE,
                        null, AiFinishReason.STOP, null, 2L, 60L, null, null, null,
                        new AgentToolPresentation.WorkflowStep(completedRound1)),
                new AiMessage("live_tool_c2", AiRole.TOOL, "", null, AiMessageStatus.STREAMING,
                        null, AiFinishReason.STOP, null, 3L, 0L, null, null, null,
                        new AgentToolPresentation.WorkflowStep(runningRound2))
        );
        AiConversation conversation = new AiConversation("conv_live", "拍照保存", 1L, 3L, messages);
        AgentDualBrainView emptyDualBrain = new AgentDualBrainView(List.of(), List.of());
        AiChatUiMapper mapper = new AiChatUiMapper();

        AgentTextView defaultState = new AgentTextView(
                true, conversation, null, AgentTextView.Readiness.READY,
                true, false, true,
                AiChatPreferences.DEFAULT.withProcessDisplayMode(AiProcessDisplayMode.DEFAULT),
                1, AgentActivityView.IDLE, emptyDualBrain);
        AiChatUiState defaultUi = mapper.map(defaultState, Map.of());
        assertEquals(2, defaultUi.messages().size());
        AiMessageUi summaryUi = defaultUi.messages().get(1);
        assertTrue(summaryUi.streaming());
        assertEquals(AiMessageUi.Notice.NONE, summaryUi.notice());
        AgentToolPresentation.WorkflowSummary summary =
                (AgentToolPresentation.WorkflowSummary) summaryUi.toolPresentation();
        assertTrue(summary.isActive());
        assertEquals(2, summary.stepCount());
        assertEquals(1, summary.completedCount());
        assertEquals(1, summary.runningStepIndex());
        assertEquals("c2", summary.activeStep().callId());

        AgentTextView detailedState = new AgentTextView(
                true, conversation, null, AgentTextView.Readiness.READY,
                true, false, true,
                AiChatPreferences.DEFAULT.withProcessDisplayMode(AiProcessDisplayMode.DETAILED),
                1, AgentActivityView.IDLE, emptyDualBrain);
        AiChatUiState detailedUi = mapper.map(detailedState, Map.of());
        assertEquals(3, detailedUi.messages().size());
        assertFalse(detailedUi.messages().get(1).streaming());
        assertTrue(detailedUi.messages().get(2).streaming());
        assertEquals(AiMessageUi.Notice.NONE, detailedUi.messages().get(1).notice());
        assertEquals(AiMessageUi.Notice.NONE, detailedUi.messages().get(2).notice());
    }
}
