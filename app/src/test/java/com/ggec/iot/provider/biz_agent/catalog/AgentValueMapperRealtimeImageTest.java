package com.ggec.iot.provider.biz_agent.catalog;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.domain.ai.agent.AgentRealtimeView;
import com.ggec.iot.domain.ai.agent.AgentToolAction;
import com.ggec.iot.domain.ai.agent.AgentToolCategory;
import com.ggec.iot.domain.ai.agent.AgentToolPresentation;
import com.ggec.iot.domain.ai.agent.AgentToolTraceView;
import com.ggec.iot.domain.ai.agent.AgentTurnView;
import com.ggec.iot.domain.ai.model.AiRole;
import com.yovo.biz_agent.model.agent.AgentArchetype;
import com.yovo.biz_agent.model.media.MediaPerceptionSnapshot;
import com.yovo.biz_agent.model.session.AgentDuplex;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.AgentTurnState;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.AudioGateState;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.ExecutionChannel;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.session.SessionActivitySnapshot;
import com.yovo.biz_agent.model.session.SessionPhase;
import com.yovo.biz_agent.model.session.ToolTraceStatus;
import com.yovo.biz_agent.model.session.TransportState;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolOrigin;

import org.junit.Test;

import java.util.List;

public final class AgentValueMapperRealtimeImageTest {

    @Test
    public void mapRealtimeDistinguishesWorkflowStepAndMediaCaptureAndFiltersRawJsonOnlyTool() {
        byte[] userImg = new byte[]{1, 2, 3};
        byte[] toolImg = new byte[]{4, 5, 6};
        ContentPart.ToolTrace batteryTrace = new ContentPart.ToolTrace(
                "c_bat", "ep__pendant__pendant_get_device_info", "pendant_get_device_info",
                ToolCategory.ENDPOINT_TELEMETRY, ToolOrigin.HOST_ENDPOINT,
                ToolTraceStatus.COMPLETED,
                new ContentPart.ToolTrace.Payload("{}", "{\"battery\":85}", "battery=85"),
                null,
                new ContentPart.ToolTrace.Metrics(100L, 120L, 0));
        ContentPart.ToolTrace photoTrace = new ContentPart.ToolTrace(
                "c_photo", "ep__pendant__pendant_take_photo", "pendant_take_photo",
                ToolCategory.MEDIA_PERCEPTION, ToolOrigin.HOST_ENDPOINT,
                ToolTraceStatus.COMPLETED,
                new ContentPart.ToolTrace.Payload("{}", "{\"ok\":true}", "ok=true"),
                null,
                new ContentPart.ToolTrace.Metrics(102L, 48L, 0));
        List<AgentMessage> messages = List.of(
                new AgentMessage(
                        "m_u1", AgentMessage.Role.USER,
                        List.of(new ContentPart.Image(userImg, "image/jpeg", 100L)),
                        AgentMessage.Status.COMPLETE, "yobot", null,
                        AgentUsage.EMPTY, null, AgentMessage.FinishReason.STOP, 100L, 100L),
                new AgentMessage(
                        "m_t_raw_json", AgentMessage.Role.TOOL,
                        List.of(new ContentPart.ToolOutput("c1", "get_battery", "{\"level\":90}", false)),
                        AgentMessage.Status.COMPLETE, "yobot", null,
                        AgentUsage.EMPTY, null, AgentMessage.FinishReason.STOP, 101L, 101L),
                new AgentMessage(
                        "m_t_trace", AgentMessage.Role.TOOL,
                        List.of(batteryTrace, new ContentPart.ToolOutput("c_bat", "pendant_get_device_info", "{\"battery\":85}", false)),
                        AgentMessage.Status.COMPLETE, "yobot", null,
                        AgentUsage.EMPTY, null, AgentMessage.FinishReason.STOP, 101L, 102L),
                new AgentMessage(
                        "m_t_photo", AgentMessage.Role.TOOL,
                        List.of(
                                photoTrace,
                                new ContentPart.ToolOutput("c_photo", "pendant_take_photo", "{\"ok\":true}", false),
                                new ContentPart.Image(toolImg, "image/jpeg", 102L)),
                        AgentMessage.Status.COMPLETE, "yobot", null,
                        AgentUsage.EMPTY, null, AgentMessage.FinishReason.STOP, 102L, 102L),
                new AgentMessage(
                        "m_a1", AgentMessage.Role.ASSISTANT,
                        List.of(new ContentPart.AudioTranscript("这是一个水杯", true)),
                        AgentMessage.Status.COMPLETE, "yobot", "Qwen",
                        AgentUsage.EMPTY, null, AgentMessage.FinishReason.STOP, 103L, 103L)
        );

        AgentSessionSnapshot snap = snapshot(messages, null, null);
        AgentRealtimeView view = AgentValueMapper.mapRealtime(snap);

        assertEquals(4, view.turns().size());

        AgentTurnView userTurn = view.turns().get(0);
        assertEquals(AiRole.USER, userTurn.role());
        assertTrue(userTurn.user());
        assertTrue(userTurn.hasImage());
        assertArrayEquals(userImg, userTurn.imageBytes());

        AgentTurnView traceTurn = view.turns().get(1);
        assertEquals(AiRole.TOOL, traceTurn.role());
        assertTrue(traceTurn.toolPresentation() instanceof AgentToolPresentation.WorkflowStep);
        AgentToolPresentation.WorkflowStep step = (AgentToolPresentation.WorkflowStep) traceTurn.toolPresentation();
        assertEquals("pendant_get_device_info", step.trace().displayName());
        assertEquals(AgentToolAction.PENDANT_DEVICE_INFO, step.trace().action());
        assertEquals(AgentToolCategory.ENDPOINT_TELEMETRY, step.trace().category());
        assertEquals(AgentToolTraceView.Origin.DEVICE, step.trace().origin());
        assertEquals(AgentToolTraceView.Status.COMPLETED, step.trace().status());
        assertEquals("battery=85", step.trace().payload().summary());

        AgentTurnView toolTurn = view.turns().get(2);
        assertEquals(AiRole.TOOL, toolTurn.role());
        assertTrue(toolTurn.isTool());
        assertFalse(toolTurn.user());
        assertTrue(toolTurn.toolPresentation() instanceof AgentToolPresentation.MediaCapture);
        assertTrue(toolTurn.hasImage());
        assertArrayEquals(toolImg, toolTurn.imageBytes());

        AgentTurnView assistantTurn = view.turns().get(3);
        assertEquals(AiRole.ASSISTANT, assistantTurn.role());
        assertEquals("这是一个水杯", assistantTurn.text());
    }

    @Test
    public void mapRealtimeForcesCompactForActiveMediaCaptureAndFiltersMissingLegacyPhoto() {
        ContentPart.ToolTrace activePhoto = new ContentPart.ToolTrace(
                "c_photo_run", "ep__pendant__pendant_take_photo", "pendant_take_photo",
                ToolCategory.MEDIA_PERCEPTION, ToolOrigin.HOST_ENDPOINT,
                ToolTraceStatus.EXECUTING,
                ContentPart.ToolTrace.Payload.inputOnly("{}"),
                null,
                ContentPart.ToolTrace.Metrics.started(200L));
        ContentPart.ToolTrace legacyPhoto = new ContentPart.ToolTrace(
                "c_photo_legacy", "ep__pendant__pendant_take_photo", "pendant_take_photo",
                ToolCategory.MEDIA_PERCEPTION, ToolOrigin.HOST_ENDPOINT,
                ToolTraceStatus.COMPLETED,
                new ContentPart.ToolTrace.Payload("{}", "{\"ok\":true,\"imageBytes\":111791}", "imageBytes=111791"),
                null,
                new ContentPart.ToolTrace.Metrics(200L, 52L, 0));

        AgentMessage runningMsg = new AgentMessage(
                "m_t_photo_run", AgentMessage.Role.TOOL,
                List.of(activePhoto),
                AgentMessage.Status.STREAMING, "yobot", null,
                AgentUsage.EMPTY, null, null, 200L, 200L);
        AgentMessage legacyMsg = new AgentMessage(
                "m_t_photo_no_blob", AgentMessage.Role.TOOL,
                List.of(legacyPhoto, new ContentPart.ToolOutput("c_photo_legacy", "pendant_take_photo", "{\"ok\":true}", false)),
                AgentMessage.Status.COMPLETE, "yobot", null,
                AgentUsage.EMPTY, null, AgentMessage.FinishReason.STOP, 200L, 252L);

        AgentRealtimeView view = AgentValueMapper.mapRealtime(snapshot(List.of(runningMsg, legacyMsg), null, null));
        assertEquals(1, view.turns().size());
        assertTrue(view.turns().get(0).toolPresentation() instanceof AgentToolPresentation.WorkflowStep);
        AgentToolPresentation.WorkflowStep step = (AgentToolPresentation.WorkflowStep) view.turns().get(0).toolPresentation();
        assertEquals(AgentToolAction.TAKE_PHOTO, step.trace().action());
        assertEquals(AgentToolTraceView.Status.EXECUTING, step.trace().status());
        assertFalse(view.turns().get(0).finalTranscript());
    }

    @Test
    public void mapRealtimeConvergesToolFailureToTypedFailureKindAndCompactPresentation() {
        ContentPart.ToolTrace failedPhoto = new ContentPart.ToolTrace(
                "c_photo_fail", "ep__pendant__pendant_take_photo", "pendant_take_photo",
                ToolCategory.MEDIA_PERCEPTION, ToolOrigin.HOST_ENDPOINT,
                ToolTraceStatus.FAILED,
                new ContentPart.ToolTrace.Payload("{}", "{\"ok\":false,\"error\":\"CAMERA_COVERED\"}", "Camera cover is closed"),
                new ContentPart.ToolTrace.FailureDetail("CAMERA_COVERED", "Camera cover is closed"),
                new ContentPart.ToolTrace.Metrics(300L, 23L, 0));
        AgentMessage failedMsg = new AgentMessage(
                "m_t_fail", AgentMessage.Role.TOOL,
                List.of(failedPhoto),
                AgentMessage.Status.COMPLETE, "yobot", null,
                AgentUsage.EMPTY, null, AgentMessage.FinishReason.STOP, 300L, 323L);

        AgentRealtimeView view = AgentValueMapper.mapRealtime(snapshot(List.of(failedMsg), null, null));
        assertEquals(1, view.turns().size());
        assertTrue(view.turns().get(0).toolPresentation() instanceof AgentToolPresentation.WorkflowStep);
        AgentToolPresentation.WorkflowStep step = (AgentToolPresentation.WorkflowStep) view.turns().get(0).toolPresentation();
        assertEquals(AgentToolAction.TAKE_PHOTO, step.trace().action());
        assertEquals(AgentToolTraceView.Status.FAILED, step.trace().status());
        assertEquals(AgentToolTraceView.FailureKind.CAMERA_COVERED, step.trace().failure().kind());
    }

    private static AgentSessionSnapshot snapshot(
            List<AgentMessage> messages,
            String liveUserText,
            String liveAssistantText) {
        return new AgentSessionSnapshot(
                "s1",
                "yobot",
                AgentArchetype.REALTIME_STREAM,
                ExecutionChannel.AUDIO_REALTIME,
                RealtimeSessionMode.INTERACTIVE_CALL,
                SessionPhase.RUNNING,
                TransportState.CONNECTED,
                AgentTurnState.IDLE,
                AudioGateState.OPEN,
                "Qwen",
                null,
                AgentDuplex.FULL_DUPLEX,
                false,
                MediaPerceptionSnapshot.EMPTY,
                false,
                0f,
                liveUserText,
                liveAssistantText,
                messages,
                null,
                null,
                100L,
                200L,
                SessionActivitySnapshot.IDLE,
                null);
    }
}
