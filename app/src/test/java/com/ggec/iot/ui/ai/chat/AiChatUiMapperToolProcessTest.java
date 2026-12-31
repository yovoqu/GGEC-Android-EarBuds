package com.ggec.iot.ui.ai.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.domain.ai.agent.AgentActivityView;
import com.ggec.iot.domain.ai.agent.AgentDualBrainView;
import com.ggec.iot.domain.ai.agent.AgentTextView;
import com.ggec.iot.domain.ai.agent.AgentToolAction;
import com.ggec.iot.domain.ai.agent.AgentToolCategory;
import com.ggec.iot.domain.ai.agent.AgentToolPresentation;
import com.ggec.iot.domain.ai.agent.AgentToolTraceView;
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
    public void defaultModeSummarizesMultiRoundToolsAndDetailedModeShowsEachConcreteRound() {
        AgentToolTraceView step1 = new AgentToolTraceView(
                "c1", "ep__pendant__pendant_get_device_info", "pendant_get_device_info",
                AgentToolCategory.ENDPOINT_TELEMETRY, AgentToolTraceView.Origin.DEVICE,
                AgentToolTraceView.Status.COMPLETED,
                new AgentToolTraceView.Payload("{}", "{\"battery\":85}", "battery=85"),
                null,
                new AgentToolTraceView.Metrics(10L, 100L, 0));
        AgentToolTraceView step2 = new AgentToolTraceView(
                "c2", "ep__hs__hs_get_battery", "hs_get_battery",
                AgentToolCategory.ENDPOINT_TELEMETRY, AgentToolTraceView.Origin.DEVICE,
                AgentToolTraceView.Status.COMPLETED,
                new AgentToolTraceView.Payload("{}", "{\"left\":90}", "left=90"),
                null,
                new AgentToolTraceView.Metrics(110L, 80L, 0));

        List<AiMessage> messages = List.of(
                new AiMessage("u1", AiRole.USER, "看看吊坠和耳机电量", null, AiMessageStatus.COMPLETE,
                        null, AiFinishReason.STOP, null, 1L, 0L, null, null, null, null),
                new AiMessage("t1", AiRole.TOOL, "", null, AiMessageStatus.COMPLETE,
                        null, AiFinishReason.STOP, null, 2L, 100L, null, null, null,
                        new AgentToolPresentation.WorkflowStep(step1)),
                new AiMessage("t2", AiRole.TOOL, "", null, AiMessageStatus.COMPLETE,
                        null, AiFinishReason.STOP, null, 3L, 80L, null, null, null,
                        new AgentToolPresentation.WorkflowStep(step2)),
                new AiMessage("a1", AiRole.ASSISTANT, "吊坠 85%，耳机 90%", null, AiMessageStatus.COMPLETE,
                        null, AiFinishReason.STOP, "Qwen", 4L, 200L, null, null, null, null)
        );
        AiConversation conversation = new AiConversation("conv_1", "电量查询", 1L, 4L, messages);
        AgentDualBrainView emptyDualBrain = new AgentDualBrainView(List.of(), List.of());

        AiChatUiMapper mapper = new AiChatUiMapper();

        AgentTextView defaultState = new AgentTextView(
                true, conversation, null, AgentTextView.Readiness.READY,
                false, false, true,
                AiChatPreferences.DEFAULT.withProcessDisplayMode(AiProcessDisplayMode.DEFAULT),
                1, AgentActivityView.IDLE, emptyDualBrain);
        AiChatUiState defaultUi = mapper.map(defaultState, Map.of());
        assertEquals(3, defaultUi.messages().size());
        assertTrue(defaultUi.messages().get(1).toolPresentation() instanceof AgentToolPresentation.WorkflowSummary);
        AgentToolPresentation.WorkflowSummary summary =
                (AgentToolPresentation.WorkflowSummary) defaultUi.messages().get(1).toolPresentation();
        assertEquals(AgentToolTraceView.Status.COMPLETED, summary.status());
        assertEquals(2, summary.stepCount());
        assertEquals(180L, summary.totalDurationMs());

        AgentTextView detailedState = new AgentTextView(
                true, conversation, null, AgentTextView.Readiness.READY,
                false, false, true,
                AiChatPreferences.DEFAULT.withProcessDisplayMode(AiProcessDisplayMode.DETAILED),
                1, AgentActivityView.IDLE, emptyDualBrain);
        AiChatUiState detailedUi = mapper.map(detailedState, Map.of());
        assertEquals(4, detailedUi.messages().size());
        AgentToolPresentation.WorkflowStep first =
                (AgentToolPresentation.WorkflowStep) detailedUi.messages().get(1).toolPresentation();
        AgentToolPresentation.WorkflowStep second =
                (AgentToolPresentation.WorkflowStep) detailedUi.messages().get(2).toolPresentation();
        assertEquals(AgentToolAction.PENDANT_DEVICE_INFO, first.trace().action());
        assertEquals(AgentToolAction.HEADSET_BATTERY, second.trace().action());
    }
}
