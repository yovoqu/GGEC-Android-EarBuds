package com.ggec.iot.provider.biz_agent.catalog;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.domain.ai.agent.AgentTextView;
import com.ggec.iot.domain.ai.agent.AgentToolCategory;
import com.ggec.iot.domain.ai.agent.AgentToolPresentation;
import com.ggec.iot.domain.ai.agent.AgentToolTraceView;
import com.ggec.iot.domain.ai.model.AiMessage;
import com.ggec.iot.domain.ai.model.AiMessageStatus;
import com.ggec.iot.domain.ai.model.AiProcessDisplayMode;
import com.ggec.iot.domain.ai.model.AiRole;
import com.ggec.iot.domain.ai.model.AiSettings;
import com.ggec.iot.testing.ai.AiFixtures;
import com.ggec.iot.ui.ai.chat.AiChatUiMapper;
import com.ggec.iot.ui.ai.chat.AiChatUiState;
import com.ggec.iot.ui.ai.chat.AiMessageUi;
import com.yovo.biz_agent.model.agent.AgentArchetype;
import com.yovo.biz_agent.model.media.MediaPerceptionSnapshot;
import com.yovo.biz_agent.model.session.ActiveToolExecution;
import com.yovo.biz_agent.model.session.AgentMessage;
import com.yovo.biz_agent.model.session.AgentSessionSnapshot;
import com.yovo.biz_agent.model.session.AgentTurnPolicy;
import com.yovo.biz_agent.model.session.AgentTurnState;
import com.yovo.biz_agent.model.session.AgentUsage;
import com.yovo.biz_agent.model.session.AudioGateState;
import com.yovo.biz_agent.model.session.ContentPart;
import com.yovo.biz_agent.model.session.ExecutionChannel;
import com.yovo.biz_agent.model.session.MediaTransferState;
import com.yovo.biz_agent.model.session.RealtimeSessionMode;
import com.yovo.biz_agent.model.session.SessionActivitySnapshot;
import com.yovo.biz_agent.model.session.SessionPhase;
import com.yovo.biz_agent.model.session.ToolTraceStatus;
import com.yovo.biz_agent.model.session.TransportState;
import com.yovo.biz_agent.model.session.TurnActivityStage;
import com.yovo.biz_agent.model.tool.ToolCategory;
import com.yovo.biz_agent.model.tool.ToolExecutionClass;
import com.yovo.biz_agent.model.tool.ToolInvocationState;
import com.yovo.biz_agent.model.tool.ToolOrigin;

import org.junit.Test;

import java.util.List;
import java.util.Map;

public final class AgentValueMapperTextMultiTurnTest {

    @Test
    public void twoTurnToolSequenceSkipsToolCallOnlyAssistantsAndProducesSingleWorkflowSummary() {
        byte[] photo = new byte[]{11, 22, 33};
        List<AgentMessage> messages = List.of(
                userMsg("u1", "帮我拍张照并保存到相册", 100L),
                toolCallAssistantMsg("a_call_1", "c1", "get_camera_image", null, 110L),
                toolResultMsg("t1", completedTrace("c1", "get_camera_image", "获取摄像头画面",
                        ToolCategory.MEDIA_PERCEPTION, ToolOrigin.HOST_ENDPOINT, "已获取当前视野画面", 110L, 60L),
                        photo, 170L),
                toolCallAssistantMsg("a_call_2", "c2", "save_image_to_album", null, 180L),
                toolResultMsg("t2", completedTrace("c2", "save_image_to_album", "保存图片至相册",
                        ToolCategory.PERSONAL_DATA, ToolOrigin.BUILTIN_CORE, "已保存至系统相册「GGEC」", 180L, 90L),
                        null, 270L),
                finalAssistantMsg("a_final", "已经拍好并保存到系统相册了。", 300L)
        );

        AiSettings defaultSettings = settingsWithMode(AiProcessDisplayMode.DEFAULT);
        AgentTextView textView = AgentValueMapper.mapText(
                textSnapshot("sess_2turn", AgentTurnState.IDLE, null, messages, SessionActivitySnapshot.IDLE),
                List.of(), defaultSettings, 1);

        List<AiMessage> mapped = textView.conversation().messages();
        assertEquals(4, mapped.size());
        assertEquals(AiRole.USER, mapped.get(0).role());
        assertEquals(AiRole.TOOL, mapped.get(1).role());
        assertEquals(AiRole.TOOL, mapped.get(2).role());
        assertEquals(AiRole.ASSISTANT, mapped.get(3).role());
        assertEquals("已经拍好并保存到系统相册了。", mapped.get(3).text());

        AiChatUiState ui = new AiChatUiMapper().map(textView, Map.of());
        assertEquals(3, ui.messages().size());
        for (AiMessageUi item : ui.messages()) {
            assertFalse("No message should emit Notice.EMPTY", item.notice() == AiMessageUi.Notice.EMPTY);
        }
        assertTrue(ui.messages().get(1).toolPresentation() instanceof AgentToolPresentation.WorkflowSummary);
        AgentToolPresentation.WorkflowSummary summary =
                (AgentToolPresentation.WorkflowSummary) ui.messages().get(1).toolPresentation();
        assertEquals(AgentToolTraceView.Status.COMPLETED, summary.status());
        assertEquals(2, summary.steps().size());
        assertEquals(2, summary.stepCount());
        assertEquals(150L, summary.totalDurationMs());
        assertEquals(1, summary.mediaAttachments().size());
        assertArrayEquals(photo, summary.mediaAttachments().get(0).bytes());
    }

    @Test
    public void threeTurnToolSequenceWithIntermediateReasoningKeepsAllThreeStepsGrouped() {
        List<AgentMessage> messages = List.of(
                userMsg("u1", "查电量、拍照并存相册", 100L),
                toolCallAssistantMsg("a_call_1", "c1", "pendant_get_device_info", "先查设备电量", 110L),
                toolResultMsg("t1", completedTrace("c1", "pendant_get_device_info", "查询吊坠状态",
                        ToolCategory.ENDPOINT_TELEMETRY, ToolOrigin.HOST_ENDPOINT, "电量 88%", 110L, 40L),
                        null, 150L),
                toolCallAssistantMsg("a_call_2", "c2", "get_camera_image", "再获取摄像头画面", 160L),
                toolResultMsg("t2", completedTrace("c2", "get_camera_image", "获取摄像头画面",
                        ToolCategory.MEDIA_PERCEPTION, ToolOrigin.HOST_ENDPOINT, "已获取当前视野画面", 160L, 75L),
                        new byte[]{1, 2}, 235L),
                toolCallAssistantMsg("a_call_3", "c3", "save_image_to_album", null, 240L),
                toolResultMsg("t3", completedTrace("c3", "save_image_to_album", "保存图片至相册",
                        ToolCategory.PERSONAL_DATA, ToolOrigin.BUILTIN_CORE, "已保存至系统相册「GGEC」", 240L, 55L),
                        null, 295L),
                finalAssistantMsg("a_final", "电量 88%，照片已保存。", 320L)
        );

        AgentTextView textView = AgentValueMapper.mapText(
                textSnapshot("sess_3turn", AgentTurnState.IDLE, null, messages, SessionActivitySnapshot.IDLE),
                List.of(), settingsWithMode(AiProcessDisplayMode.DEFAULT), 1);

        assertEquals(5, textView.conversation().messages().size());
        AiChatUiState ui = new AiChatUiMapper().map(textView, Map.of());
        assertEquals(3, ui.messages().size());
        for (AiMessageUi item : ui.messages()) {
            assertFalse(item.notice() == AiMessageUi.Notice.EMPTY);
        }
        AgentToolPresentation.WorkflowSummary summary =
                (AgentToolPresentation.WorkflowSummary) ui.messages().get(1).toolPresentation();
        assertNotNull(summary);
        assertEquals(3, summary.steps().size());
        assertEquals("c1", summary.steps().get(0).callId());
        assertEquals("c2", summary.steps().get(1).callId());
        assertEquals("c3", summary.steps().get(2).callId());
    }

    @Test
    public void liveInFlightToolMergesWithCompletedRoundOneIntoRunningTwoStepWorkflowSummary() {
        byte[] photo = new byte[]{7, 8, 9};
        List<AgentMessage> persisted = List.of(
                userMsg("u1", "拍张照并保存", 100L),
                toolCallAssistantMsg("a_call_1", "c1", "get_camera_image", null, 110L),
                toolResultMsg("t1", completedTrace("c1", "get_camera_image", "获取摄像头画面",
                        ToolCategory.MEDIA_PERCEPTION, ToolOrigin.HOST_ENDPOINT, "已获取当前视野画面", 110L, 60L),
                        photo, 170L)
        );
        ActiveToolExecution duplicateRound1 = new ActiveToolExecution(
                "c1", "get_camera_image", ToolCategory.MEDIA_PERCEPTION,
                ToolExecutionClass.INTERACTIVE_TURN, ToolOrigin.HOST_ENDPOINT,
                ToolInvocationState.EXECUTING, true, false, null, 0, 110L);
        ActiveToolExecution liveRound2 = new ActiveToolExecution(
                "c2", "save_image_to_album", ToolCategory.PERSONAL_DATA,
                ToolExecutionClass.INTERACTIVE_TURN, ToolOrigin.BUILTIN_CORE,
                ToolInvocationState.EXECUTING, false, false, null, 0, 190L);
        SessionActivitySnapshot activity = new SessionActivitySnapshot(
                TurnActivityStage.EXECUTING_TOOL,
                List.of(duplicateRound1, liveRound2),
                MediaTransferState.IDLE,
                null,
                null,
                190L);

        AgentTextView textView = AgentValueMapper.mapText(
                textSnapshot("sess_live_tool", AgentTurnState.THINKING, null, persisted, activity),
                List.of(), settingsWithMode(AiProcessDisplayMode.DEFAULT), 1);

        assertTrue(textView.generating());
        List<AiMessage> mapped = textView.conversation().messages();
        // USER + completed TOOL_1 + live TOOL_2 (no duplicate c1, no empty assistant bubble)
        assertEquals(3, mapped.size());
        assertEquals(AiRole.TOOL, mapped.get(1).role());
        assertEquals(AiRole.TOOL, mapped.get(2).role());
        assertEquals(AiMessageStatus.STREAMING, mapped.get(2).status());
        assertEquals("live_tool_c2", mapped.get(2).id());

        AiChatUiState ui = new AiChatUiMapper().map(textView, Map.of());
        assertEquals(2, ui.messages().size());
        AiMessageUi toolCard = ui.messages().get(1);
        assertTrue(toolCard.streaming());
        assertTrue(toolCard.toolPresentation() instanceof AgentToolPresentation.WorkflowSummary);
        AgentToolPresentation.WorkflowSummary summary =
                (AgentToolPresentation.WorkflowSummary) toolCard.toolPresentation();
        assertEquals(AgentToolTraceView.Status.EXECUTING, summary.status());
        assertTrue(summary.isActive());
        assertEquals(2, summary.steps().size());
        assertEquals(1, summary.completedCount());
        assertEquals(1, summary.runningStepIndex());
        assertNotNull(summary.activeStep());
        assertEquals("c2", summary.activeStep().callId());
        assertEquals(AgentToolCategory.PERSONAL_DATA, summary.activeStep().category());
        assertEquals(1, summary.mediaAttachments().size());
        assertArrayEquals(photo, summary.mediaAttachments().get(0).bytes());
    }

    @Test
    public void liveAwaitingApprovalToolProjectsAwaitingApprovalStatus() {
        ActiveToolExecution awaiting = new ActiveToolExecution(
                "c_hitl", "pendant_set_led", ToolCategory.ENDPOINT_CONTROL,
                ToolExecutionClass.INTERACTIVE_TURN, ToolOrigin.HOST_ENDPOINT,
                ToolInvocationState.AWAITING_HUMAN, false, false, null, 0, 200L);
        SessionActivitySnapshot activity = new SessionActivitySnapshot(
                TurnActivityStage.AWAITING_APPROVAL,
                List.of(awaiting),
                MediaTransferState.IDLE,
                null,
                "pendant_set_led",
                200L);

        AgentTextView textView = AgentValueMapper.mapText(
                textSnapshot("sess_hitl", AgentTurnState.THINKING, null,
                        List.of(userMsg("u1", "打开指示灯", 100L)), activity),
                List.of(), settingsWithMode(AiProcessDisplayMode.DEFAULT), 1);

        AiMessage liveTool = textView.conversation().messages().get(1);
        AgentToolPresentation.WorkflowStep step =
                (AgentToolPresentation.WorkflowStep) liveTool.toolPresentation();
        assertNotNull(step);
        assertEquals(AgentToolTraceView.Status.AWAITING_APPROVAL, step.trace().status());
        assertEquals(AgentToolCategory.ENDPOINT_CONTROL, step.trace().category());
    }

    @Test
    public void liveStreamingTextReasoningAndThinkingPlaceholderProjectWithoutDuplication() {
        List<AgentMessage> afterUser = List.of(userMsg("u1", "今天天气怎么样", 100L));

        // 1. THINKING with no active tools yet -> emits streaming assistant placeholder
        SessionActivitySnapshot preparing = SessionActivitySnapshot.ofStage(
                TurnActivityStage.PREPARING_CONTEXT, 120L);
        AgentTextView thinkingView = AgentValueMapper.mapText(
                textSnapshot("sess_stream", AgentTurnState.THINKING, "", afterUser, preparing),
                List.of(), settingsWithMode(AiProcessDisplayMode.DEFAULT), 1);
        assertEquals(2, thinkingView.conversation().messages().size());
        AiMessage placeholder = thinkingView.conversation().messages().get(1);
        assertEquals("live_assistant_sess_stream", placeholder.id());
        assertEquals(AiRole.ASSISTANT, placeholder.role());
        assertEquals(AiMessageStatus.STREAMING, placeholder.status());
        assertEquals("", placeholder.text());
        assertNull(placeholder.reasoning());

        // 2. Streaming reasoning + text -> both projected on live_assistant_<sessionId>
        SessionActivitySnapshot reasoningActivity = new SessionActivitySnapshot(
                TurnActivityStage.STREAMING_TEXT,
                List.of(),
                MediaTransferState.IDLE,
                "正在整理天气结论",
                null,
                150L);
        AgentTextView streamingView = AgentValueMapper.mapText(
                textSnapshot("sess_stream", AgentTurnState.THINKING, "今天晴转多云", afterUser, reasoningActivity),
                List.of(), settingsWithMode(AiProcessDisplayMode.DEFAULT), 1);
        assertEquals(2, streamingView.conversation().messages().size());
        AiMessage live = streamingView.conversation().messages().get(1);
        assertEquals("live_assistant_sess_stream", live.id());
        assertEquals("今天晴转多云", live.text());
        assertEquals("正在整理天气结论", live.reasoning());
        assertEquals(AiMessageStatus.STREAMING, live.status());

        // 3. If final assistant with same text is already persisted -> no duplicate appended
        List<AgentMessage> alreadyPersisted = List.of(
                userMsg("u1", "今天天气怎么样", 100L),
                finalAssistantMsg("a1", "今天晴转多云", 200L));
        AgentTextView dedupView = AgentValueMapper.mapText(
                textSnapshot("sess_stream", AgentTurnState.SPEAKING, "今天晴转多云", alreadyPersisted, reasoningActivity),
                List.of(), settingsWithMode(AiProcessDisplayMode.DEFAULT), 1);
        assertEquals(2, dedupView.conversation().messages().size());
        assertEquals("a1", dedupView.conversation().messages().get(1).id());
    }

    @Test
    public void failedToolTraceStripsRawEnglishFailureMessageFromSummary() {
        ContentPart.ToolTrace failedTrace = new ContentPart.ToolTrace(
                "c_fail",
                "ep__pendant__pendant_take_photo",
                "获取摄像头画面",
                ToolCategory.MEDIA_PERCEPTION,
                ToolOrigin.HOST_ENDPOINT,
                ToolTraceStatus.FAILED,
                new ContentPart.ToolTrace.Payload(
                        "{}",
                        "{\"ok\":false,\"error\":\"NOT_CONNECTED\",\"message\":\"AI Pendant is not connected or ready.\"}",
                        "AI Pendant is not connected or ready."),
                new ContentPart.ToolTrace.FailureDetail("NOT_CONNECTED", "AI Pendant is not connected or ready."),
                new ContentPart.ToolTrace.Metrics(100L, 45L, 0));

        AgentToolTraceView mapped = AgentValueMapper.mapToolTrace(failedTrace);
        assertEquals(AgentToolTraceView.Status.FAILED, mapped.status());
        assertNotNull(mapped.failure());
        assertEquals(AgentToolTraceView.FailureKind.DEVICE_DISCONNECTED, mapped.failure().kind());
        assertNull("FAILED step must never leak raw English failure.message() into payload.summary()",
                mapped.payload().summary());

        ContentPart.ToolTrace succeededTrace = completedTrace(
                "c_ok", "get_camera_image", "获取摄像头画面",
                ToolCategory.MEDIA_PERCEPTION, ToolOrigin.HOST_ENDPOINT, "已获取当前视野画面", 200L, 50L);
        AgentToolTraceView mappedOk = AgentValueMapper.mapToolTrace(succeededTrace);
        assertEquals("已获取当前视野画面", mappedOk.payload().summary());
    }

    @Test
    public void intermediateAssistantWithNonBlankTextAndToolInvocationIsPreserved() {
        AgentMessage preambleAssistant = new AgentMessage(
                "a_pre",
                AgentMessage.Role.ASSISTANT,
                List.of(
                        new ContentPart.Text("我先帮你拍一张照片看看。"),
                        new ContentPart.ToolInvocation("c1", "get_camera_image", "{}")),
                AgentMessage.Status.COMPLETE,
                "agent.test",
                "Qwen",
                AgentUsage.EMPTY,
                null,
                AgentMessage.FinishReason.TOOL_CALLS,
                110L,
                115L);
        List<AgentMessage> messages = List.of(
                userMsg("u1", "看看桌上有什么", 100L),
                preambleAssistant,
                toolResultMsg("t1", completedTrace("c1", "get_camera_image", "获取摄像头画面",
                        ToolCategory.MEDIA_PERCEPTION, ToolOrigin.HOST_ENDPOINT, "已获取当前视野画面", 120L, 50L),
                        null, 170L)
        );

        AgentTextView textView = AgentValueMapper.mapText(
                textSnapshot("sess_preamble", AgentTurnState.IDLE, null, messages, SessionActivitySnapshot.IDLE),
                List.of(), settingsWithMode(AiProcessDisplayMode.DEFAULT), 1);

        assertEquals(3, textView.conversation().messages().size());
        assertEquals("我先帮你拍一张照片看看。", textView.conversation().messages().get(1).text());
    }

    private static AiSettings settingsWithMode(AiProcessDisplayMode mode) {
        AiSettings base = AiFixtures.readySettings();
        return base.withPreferences(base.preferences().withProcessDisplayMode(mode));
    }

    private static AgentMessage userMsg(String id, String text, long ts) {
        return new AgentMessage(
                id, AgentMessage.Role.USER, List.of(new ContentPart.Text(text)),
                AgentMessage.Status.COMPLETE, "agent.test", null,
                AgentUsage.EMPTY, null, AgentMessage.FinishReason.STOP, ts, ts);
    }

    private static AgentMessage toolCallAssistantMsg(
            String id, String callId, String toolName, String reasoning, long ts) {
        List<ContentPart> parts = reasoning == null
                ? List.of(new ContentPart.ToolInvocation(callId, toolName, "{}"))
                : List.of(new ContentPart.Reasoning(reasoning),
                        new ContentPart.ToolInvocation(callId, toolName, "{}"));
        return new AgentMessage(
                id, AgentMessage.Role.ASSISTANT, parts,
                AgentMessage.Status.COMPLETE, "agent.test", "Qwen",
                AgentUsage.EMPTY, null, AgentMessage.FinishReason.TOOL_CALLS, ts, ts);
    }

    private static ContentPart.ToolTrace completedTrace(
            String callId,
            String toolName,
            String displayName,
            ToolCategory category,
            ToolOrigin origin,
            String summary,
            long startMs,
            long durationMs) {
        return new ContentPart.ToolTrace(
                callId, toolName, displayName, category, origin,
                ToolTraceStatus.COMPLETED,
                new ContentPart.ToolTrace.Payload("{}", "{\"ok\":true}", summary),
                null,
                new ContentPart.ToolTrace.Metrics(startMs, durationMs, 0));
    }

    private static AgentMessage toolResultMsg(
            String id, ContentPart.ToolTrace trace, byte[] imageBytes, long updatedMs) {
        List<ContentPart> parts = imageBytes == null
                ? List.of(trace, new ContentPart.ToolOutput(trace.callId(), trace.toolName(), "{\"ok\":true}", false))
                : List.of(trace,
                        new ContentPart.ToolOutput(trace.callId(), trace.toolName(), "{\"ok\":true}", false),
                        new ContentPart.Image(imageBytes, "image/jpeg", updatedMs));
        return new AgentMessage(
                id, AgentMessage.Role.TOOL, parts,
                AgentMessage.Status.COMPLETE, "agent.test", null,
                AgentUsage.EMPTY, null, AgentMessage.FinishReason.STOP,
                trace.metrics().startedAtMs(), updatedMs);
    }

    private static AgentMessage finalAssistantMsg(String id, String text, long ts) {
        return new AgentMessage(
                id, AgentMessage.Role.ASSISTANT, List.of(new ContentPart.Text(text)),
                AgentMessage.Status.COMPLETE, "agent.test", "Qwen",
                AgentUsage.EMPTY, null, AgentMessage.FinishReason.STOP, ts, ts);
    }

    private static AgentSessionSnapshot textSnapshot(
            String sessionId,
            AgentTurnState turnState,
            String liveAssistantText,
            List<AgentMessage> messages,
            SessionActivitySnapshot activity) {
        return new AgentSessionSnapshot(
                sessionId,
                "agent.test",
                AgentArchetype.TURN_BASED,
                ExecutionChannel.TEXT_CONCURRENT,
                RealtimeSessionMode.INTERACTIVE_CALL,
                turnState == AgentTurnState.IDLE ? SessionPhase.STANDBY : SessionPhase.RUNNING,
                TransportState.DISCONNECTED,
                turnState,
                AudioGateState.MUTED,
                "Qwen",
                null,
                AgentTurnPolicy.TURN_BY_TURN,
                false,
                MediaPerceptionSnapshot.EMPTY,
                false,
                0f,
                null,
                liveAssistantText,
                messages,
                null,
                null,
                100L,
                300L,
                activity,
                null);
    }
}
