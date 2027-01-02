package com.ggec.iot.provider.biz_agent.catalog;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.domain.ai.agent.AgentRealtimeView;
import com.ggec.iot.domain.ai.agent.AgentTextView;
import com.ggec.iot.domain.ai.agent.AgentToolCategory;
import com.ggec.iot.domain.ai.agent.AgentToolPresentation;
import com.ggec.iot.domain.ai.agent.AgentToolTraceView;
import com.ggec.iot.domain.ai.agent.AgentTurnView;
import com.ggec.iot.domain.ai.agent.ToolMediaAttachment;
import com.ggec.iot.domain.ai.model.AiMessage;
import com.ggec.iot.domain.ai.model.AiMessageOrigin;
import com.ggec.iot.domain.ai.model.AiRole;
import com.ggec.iot.testing.ai.AiFixtures;
import com.yovo.biz_agent.model.agent.AgentArchetype;
import com.yovo.biz_agent.model.media.MediaPerceptionSnapshot;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.AgentTurnPolicy;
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
    public void mapRealtimeUnifiesPhotoAndTelemetryAsWorkflowStepAndFiltersRawJsonOnlyTool() {
        byte[] userImg = new byte[]{1, 2, 3};
        byte[] toolImg = new byte[]{4, 5, 6};
        ContentPart.ToolTrace batteryTrace = new ContentPart.ToolTrace(
                "c_bat", "ep__pendant__pendant_get_device_info", "查询吊坠状态",
                ToolCategory.ENDPOINT_TELEMETRY, ToolOrigin.HOST_ENDPOINT,
                ToolTraceStatus.COMPLETED,
                new ContentPart.ToolTrace.Payload("{}", "{\"battery\":85}", "battery=85"),
                null,
                new ContentPart.ToolTrace.Metrics(100L, 120L, 0));
        ContentPart.ToolTrace photoTrace = new ContentPart.ToolTrace(
                "c_photo", "ep__pendant__pendant_take_photo", "拍摄照片",
                ToolCategory.MEDIA_PERCEPTION, ToolOrigin.HOST_ENDPOINT,
                ToolTraceStatus.COMPLETED,
                new ContentPart.ToolTrace.Payload("{}", "{\"ok\":true}", "已拍摄照片"),
                null,
                new ContentPart.ToolTrace.Metrics(102L, 48L, 0));
        List<AgentMessage> messages = List.of(
                new AgentMessage(
                        "m_u1", AgentMessage.Role.USER,
                        List.of(new ContentPart.Image(userImg, "image/jpeg", 100L)),
                        AgentMessage.Status.COMPLETE, "agent.test", null,
                        AgentUsage.EMPTY, null, AgentMessage.FinishReason.STOP, 100L, 100L),
                new AgentMessage(
                        "m_t_raw_json", AgentMessage.Role.TOOL,
                        List.of(new ContentPart.ToolOutput("c1", "get_battery", "{\"level\":90}", false)),
                        AgentMessage.Status.COMPLETE, "agent.test", null,
                        AgentUsage.EMPTY, null, AgentMessage.FinishReason.STOP, 101L, 101L),
                new AgentMessage(
                        "m_t_trace", AgentMessage.Role.TOOL,
                        List.of(batteryTrace, new ContentPart.ToolOutput("c_bat", "pendant_get_device_info", "{\"battery\":85}", false)),
                        AgentMessage.Status.COMPLETE, "agent.test", null,
                        AgentUsage.EMPTY, null, AgentMessage.FinishReason.STOP, 101L, 102L),
                new AgentMessage(
                        "m_t_photo", AgentMessage.Role.TOOL,
                        List.of(
                                photoTrace,
                                new ContentPart.ToolOutput("c_photo", "pendant_take_photo", "{\"ok\":true}", false),
                                new ContentPart.Image(toolImg, "image/jpeg", 102L)),
                        AgentMessage.Status.COMPLETE, "agent.test", null,
                        AgentUsage.EMPTY, null, AgentMessage.FinishReason.STOP, 102L, 102L),
                new AgentMessage(
                        "m_a1", AgentMessage.Role.ASSISTANT,
                        List.of(new ContentPart.AudioTranscript("这是一个水杯", true)),
                        AgentMessage.Status.COMPLETE, "agent.test", "Qwen",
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
        assertEquals("查询吊坠状态", step.trace().displayName());
        assertEquals(AgentToolCategory.ENDPOINT_TELEMETRY, step.trace().category());
        assertEquals(AgentToolTraceView.Origin.DEVICE, step.trace().origin());
        assertEquals(AgentToolTraceView.Status.COMPLETED, step.trace().status());
        assertEquals("battery=85", step.trace().payload().summary());

        AgentTurnView photoTurn = view.turns().get(2);
        assertEquals(AiRole.TOOL, photoTurn.role());
        assertTrue(photoTurn.isTool());
        assertFalse(photoTurn.user());
        assertFalse("工具图片归属 toolPresentation.mediaAttachments，不放在消息级 imageBytes", photoTurn.hasImage());
        assertNull(photoTurn.imageBytes());
        assertTrue(photoTurn.toolPresentation() instanceof AgentToolPresentation.WorkflowStep);
        AgentToolPresentation.WorkflowStep photoStep =
                (AgentToolPresentation.WorkflowStep) photoTurn.toolPresentation();
        assertEquals("拍摄照片", photoStep.trace().displayName());
        assertEquals(1, photoStep.mediaAttachments().size());
        ToolMediaAttachment attachment = photoStep.mediaAttachments().get(0);
        assertTrue(attachment.hasBytes());
        assertArrayEquals(toolImg, attachment.bytes());
        assertEquals("image/jpeg", attachment.mimeType());

        AgentTurnView assistantTurn = view.turns().get(3);
        assertEquals(AiRole.ASSISTANT, assistantTurn.role());
        assertEquals("这是一个水杯", assistantTurn.text());
    }

    @Test
    public void mapRealtimePreservesActiveAndReloadedHistoricalPhotoStepsWithoutBytes() {
        ContentPart.ToolTrace activePhoto = new ContentPart.ToolTrace(
                "c_photo_run", "ep__pendant__pendant_take_photo", "拍摄照片",
                ToolCategory.MEDIA_PERCEPTION, ToolOrigin.HOST_ENDPOINT,
                ToolTraceStatus.EXECUTING,
                ContentPart.ToolTrace.Payload.inputOnly("{}"),
                null,
                ContentPart.ToolTrace.Metrics.started(200L));
        ContentPart.ToolTrace historicalPhoto = new ContentPart.ToolTrace(
                "c_photo_hist", "ep__pendant__pendant_take_photo", "拍摄照片",
                ToolCategory.MEDIA_PERCEPTION, ToolOrigin.HOST_ENDPOINT,
                ToolTraceStatus.COMPLETED,
                new ContentPart.ToolTrace.Payload("{}", "{\"ok\":true}", "已拍摄照片"),
                null,
                new ContentPart.ToolTrace.Metrics(200L, 52L, 0));

        AgentMessage runningMsg = new AgentMessage(
                "m_t_photo_run", AgentMessage.Role.TOOL,
                List.of(activePhoto),
                AgentMessage.Status.STREAMING, "agent.test", null,
                AgentUsage.EMPTY, null, null, 200L, 200L);
        AgentMessage historicalMsg = new AgentMessage(
                "m_t_photo_hist", AgentMessage.Role.TOOL,
                List.of(
                        historicalPhoto,
                        new ContentPart.ToolOutput("c_photo_hist", "pendant_take_photo", "{\"ok\":true}", false),
                        new ContentPart.DataRef("inline://image/200", "image/jpeg", "image (111791 bytes, capturedAtMs=200)")),
                AgentMessage.Status.COMPLETE, "agent.test", null,
                AgentUsage.EMPTY, null, AgentMessage.FinishReason.STOP, 200L, 252L);

        AgentRealtimeView view = AgentValueMapper.mapRealtime(snapshot(List.of(runningMsg, historicalMsg), null, null));
        assertEquals(2, view.turns().size());

        AgentToolPresentation.WorkflowStep runningStep =
                (AgentToolPresentation.WorkflowStep) view.turns().get(0).toolPresentation();
        assertEquals("拍摄照片", runningStep.trace().displayName());
        assertEquals(AgentToolTraceView.Status.EXECUTING, runningStep.trace().status());
        assertFalse(view.turns().get(0).finalTranscript());

        AgentToolPresentation.WorkflowStep historyStep =
                (AgentToolPresentation.WorkflowStep) view.turns().get(1).toolPresentation();
        assertEquals(AgentToolTraceView.Status.COMPLETED, historyStep.trace().status());
        assertEquals(1, historyStep.mediaAttachments().size());
        ToolMediaAttachment meta = historyStep.mediaAttachments().get(0);
        assertFalse(meta.hasBytes());
        assertEquals(111791L, meta.sizeBytes());
        assertEquals("image/jpeg", meta.mimeType());
        assertEquals(200L, meta.capturedAtMs());
    }

    @Test
    public void mapTextMapsToolPhotosToAttachmentsAndSkipsRawJsonToolMessages() {
        byte[] toolImg = new byte[]{9, 8, 7};
        ContentPart.ToolTrace photoTrace = new ContentPart.ToolTrace(
                "c_photo", "ep__pendant__pendant_take_photo", "拍摄照片",
                ToolCategory.MEDIA_PERCEPTION, ToolOrigin.HOST_ENDPOINT,
                ToolTraceStatus.COMPLETED,
                new ContentPart.ToolTrace.Payload("{}", "{\"ok\":true}", "已拍摄照片"),
                null,
                new ContentPart.ToolTrace.Metrics(100L, 80L, 0));
        List<AgentMessage> messages = List.of(
                new AgentMessage(
                        "m_raw_tool", AgentMessage.Role.TOOL,
                        List.of(new ContentPart.ToolOutput("c0", "legacy_tool", "{\"raw\":\"json\"}", false)),
                        AgentMessage.Status.COMPLETE, "agent.test", null,
                        AgentUsage.EMPTY, null, AgentMessage.FinishReason.STOP, 90L, 90L),
                new AgentMessage(
                        "m_photo_tool", AgentMessage.Role.TOOL,
                        List.of(photoTrace, new ContentPart.Image(toolImg, "image/jpeg", 100L)),
                        AgentMessage.Status.COMPLETE, "agent.test", null,
                        AgentUsage.EMPTY, null, AgentMessage.FinishReason.STOP, 100L, 180L));

        AgentTextView textView = AgentValueMapper.mapText(
                snapshot(messages, null, null), List.of(), AiFixtures.readySettings(), 1);

        assertEquals(1, textView.conversation().messages().size());
        AiMessage msg = textView.conversation().messages().get(0);
        assertEquals(AiRole.TOOL, msg.role());
        assertEquals("", msg.text());
        assertNull(msg.imageBytes());
        assertTrue(msg.toolPresentation() instanceof AgentToolPresentation.WorkflowStep);
        AgentToolPresentation.WorkflowStep step =
                (AgentToolPresentation.WorkflowStep) msg.toolPresentation();
        assertEquals(1, step.mediaAttachments().size());
        assertArrayEquals(toolImg, step.mediaAttachments().get(0).bytes());
    }

    @Test
    public void mapRealtimeConvergesToolFailureToTypedFailureKindAndWorkflowStep() {
        ContentPart.ToolTrace failedPhoto = new ContentPart.ToolTrace(
                "c_photo_fail", "ep__pendant__pendant_take_photo", "拍摄照片",
                ToolCategory.MEDIA_PERCEPTION, ToolOrigin.HOST_ENDPOINT,
                ToolTraceStatus.FAILED,
                new ContentPart.ToolTrace.Payload("{}", "{\"ok\":false,\"error\":\"CAMERA_COVERED\"}", "Camera cover is closed"),
                new ContentPart.ToolTrace.FailureDetail("CAMERA_COVERED", "Camera cover is closed"),
                new ContentPart.ToolTrace.Metrics(300L, 23L, 0));
        AgentMessage failedMsg = new AgentMessage(
                "m_t_fail", AgentMessage.Role.TOOL,
                List.of(failedPhoto),
                AgentMessage.Status.COMPLETE, "agent.test", null,
                AgentUsage.EMPTY, null, AgentMessage.FinishReason.STOP, 300L, 323L);

        AgentRealtimeView view = AgentValueMapper.mapRealtime(snapshot(List.of(failedMsg), null, null));
        assertEquals(1, view.turns().size());
        assertTrue(view.turns().get(0).toolPresentation() instanceof AgentToolPresentation.WorkflowStep);
        AgentToolPresentation.WorkflowStep step = (AgentToolPresentation.WorkflowStep) view.turns().get(0).toolPresentation();
        assertEquals("拍摄照片", step.trace().displayName());
        assertEquals(AgentToolTraceView.Status.FAILED, step.trace().status());
        assertEquals(AgentToolTraceView.FailureKind.CAMERA_COVERED, step.trace().failure().kind());
    }

    @Test
    public void mapToolTraceMapsAllFailureCodesToTypedFailureKinds() {
        List<String> unsupportedCodes = List.of(
                "UNSUPPORTED",
                "UNSUPPORTED_OPERATION",
                "UNSUPPORTED_SETTING",
                "UNSUPPORTED_CAPABILITY",
                "REASONER_UNAVAILABLE");
        for (String code : unsupportedCodes) {
            AgentToolTraceView mapped = AgentValueMapper.mapToolTrace(failedTrace(code));
            assertEquals("Expected UNSUPPORTED for " + code,
                    AgentToolTraceView.FailureKind.UNSUPPORTED, mapped.failure().kind());
        }

        List<String> permissionDeniedCodes = List.of(
                "TOOL_POLICY_DENIED",
                "POLICY_DENIED",
                "PERMISSION_DENIED",
                "HUMAN_REJECTED",
                "HITL_REJECTED",
                "HITL_POLICY_DENIED",
                "TOOL_GUARDRAIL_BLOCKED",
                "TOOL_RISK_EXCEEDED",
                "ARTIFACT_ACCESS_DENIED");
        for (String code : permissionDeniedCodes) {
            AgentToolTraceView mapped = AgentValueMapper.mapToolTrace(failedTrace(code));
            assertEquals("Expected PERMISSION_DENIED for " + code,
                    AgentToolTraceView.FailureKind.PERMISSION_DENIED, mapped.failure().kind());
        }

        List<String> timeoutCodes = List.of(
                "TIMEOUT",
                "TOOL_TIMEOUT",
                "MCP_TIMEOUT",
                "WORKFLOW_TOOL_TIMEOUT",
                "HITL_TIMED_OUT");
        for (String code : timeoutCodes) {
            AgentToolTraceView mapped = AgentValueMapper.mapToolTrace(failedTrace(code));
            assertEquals("Expected TIMEOUT for " + code,
                    AgentToolTraceView.FailureKind.TIMEOUT, mapped.failure().kind());
        }
    }

    @Test
    public void mapRealtimeReusesCachedTurnsReferenceWithoutReallocating() {
        byte[] toolImg = new byte[]{4, 5, 6};
        ContentPart.ToolTrace photoTrace = new ContentPart.ToolTrace(
                "c_photo", "ep__pendant__pendant_take_photo", "拍摄照片",
                ToolCategory.MEDIA_PERCEPTION, ToolOrigin.HOST_ENDPOINT,
                ToolTraceStatus.COMPLETED,
                new ContentPart.ToolTrace.Payload("{}", "{\"ok\":true}", "已拍摄照片"),
                null,
                new ContentPart.ToolTrace.Metrics(102L, 48L, 0));
        AgentMessage photoMsg = new AgentMessage(
                "m_t_photo", AgentMessage.Role.TOOL,
                List.of(photoTrace, new ContentPart.Image(toolImg, "image/jpeg", 102L)),
                AgentMessage.Status.COMPLETE, "agent.test", null,
                AgentUsage.EMPTY, null, AgentMessage.FinishReason.STOP, 102L, 102L);
        AgentSessionSnapshot snap = snapshot(List.of(photoMsg), null, null);

        AgentRealtimeView first = AgentValueMapper.mapRealtime(snap);
        AgentRealtimeView second = AgentValueMapper.mapRealtime(snap, first.turns());
        assertSame(first.turns(), second.turns());
        assertSame(first.turns().get(0), second.turns().get(0));
    }

    @Test
    public void mapsExplicitMessageOriginForProactiveCompanionAndSystem2InsightInRealtimeAndText() {
        byte[] triggerFrame = new byte[]{7, 7, 7};
        AgentMessage proactiveMsg = new AgentMessage(
                "m_proactive",
                AgentMessage.Role.ASSISTANT,
                List.of(
                        new ContentPart.Text("前方有台阶，请注意脚下"),
                        new ContentPart.Image(triggerFrame, "image/jpeg", 500L)),
                AgentMessage.Status.COMPLETE,
                "agent.primary",
                "Qwen",
                AgentUsage.EMPTY,
                null,
                AgentMessage.FinishReason.STOP,
                500L,
                510L,
                AgentMessage.MessageOrigin.PROACTIVE_COMPANION);
        AgentMessage insightMsg = new AgentMessage(
                "m_insight",
                AgentMessage.Role.ASSISTANT,
                List.of(new ContentPart.Text("深度分析：已为你整理三套方案")),
                AgentMessage.Status.COMPLETE,
                "agent.primary",
                "DeepSeek",
                AgentUsage.EMPTY,
                null,
                AgentMessage.FinishReason.STOP,
                600L,
                650L,
                AgentMessage.MessageOrigin.SYSTEM2_INSIGHT);

        AgentSessionSnapshot snap = snapshot(List.of(proactiveMsg, insightMsg), null, null);

        AgentRealtimeView rtView = AgentValueMapper.mapRealtime(snap);
        assertEquals(2, rtView.turns().size());
        assertEquals(AiMessageOrigin.PROACTIVE_COMPANION, rtView.turns().get(0).origin());
        assertArrayEquals(triggerFrame, rtView.turns().get(0).imageBytes());
        assertEquals(AiMessageOrigin.SYSTEM2_INSIGHT, rtView.turns().get(1).origin());

        AgentTextView textView = AgentValueMapper.mapText(snap, List.of(), AiFixtures.readySettings(), 1);
        assertEquals(2, textView.conversation().messages().size());
        assertEquals(AiMessageOrigin.PROACTIVE_COMPANION, textView.conversation().messages().get(0).origin());
        assertArrayEquals(triggerFrame, textView.conversation().messages().get(0).imageBytes());
        assertEquals(AiMessageOrigin.SYSTEM2_INSIGHT, textView.conversation().messages().get(1).origin());
    }

    private static ContentPart.ToolTrace failedTrace(String code) {
        return new ContentPart.ToolTrace(
                "call_" + code,
                "test_tool",
                "测试工具",
                ToolCategory.ENDPOINT_CONTROL,
                ToolOrigin.HOST_ENDPOINT,
                ToolTraceStatus.FAILED,
                new ContentPart.ToolTrace.Payload("{}", "{}", "failed"),
                new ContentPart.ToolTrace.FailureDetail(code, "detail"),
                new ContentPart.ToolTrace.Metrics(100L, 10L, 0));
    }

    private static AgentSessionSnapshot snapshot(
            List<AgentMessage> messages,
            String liveUserText,
            String liveAssistantText) {
        return new AgentSessionSnapshot(
                "s1",
                "agent.test",
                AgentArchetype.REALTIME_STREAM,
                ExecutionChannel.AUDIO_REALTIME,
                RealtimeSessionMode.INTERACTIVE_CALL,
                SessionPhase.RUNNING,
                TransportState.CONNECTED,
                AgentTurnState.IDLE,
                AudioGateState.OPEN,
                "Qwen",
                null,
                AgentTurnPolicy.BARGE_IN,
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
