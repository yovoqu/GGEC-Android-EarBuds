package com.ggec.iot.provider.biz_agent.catalog;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.domain.ai.agent.AgentRealtimeView;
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
import com.yovo.biz_agent.model.session.TransportState;

import org.junit.Test;

import java.util.List;

public final class AgentValueMapperRealtimeImageTest {

    @Test
    public void mapRealtimeDistinguishesUserImageToolImageAndFiltersJsonOnlyTool() {
        byte[] userImg = new byte[]{1, 2, 3};
        byte[] toolImg = new byte[]{4, 5, 6};
        List<AgentMessage> messages = List.of(
                new AgentMessage(
                        "m_u1", AgentMessage.Role.USER,
                        List.of(new ContentPart.Image(userImg, "image/jpeg", 100L)),
                        AgentMessage.Status.COMPLETE, "yobot", null,
                        AgentUsage.EMPTY, null, AgentMessage.FinishReason.STOP, 100L, 100L),
                new AgentMessage(
                        "m_t_json", AgentMessage.Role.TOOL,
                        List.of(new ContentPart.ToolOutput("c1", "get_battery", "{\"level\":90}", false)),
                        AgentMessage.Status.COMPLETE, "yobot", null,
                        AgentUsage.EMPTY, null, AgentMessage.FinishReason.STOP, 101L, 101L),
                new AgentMessage(
                        "m_t_photo", AgentMessage.Role.TOOL,
                        List.of(
                                new ContentPart.ToolOutput("c2", "pendant_take_photo", "{\"ok\":true}", false),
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

        assertEquals(3, view.turns().size());

        AgentTurnView userTurn = view.turns().get(0);
        assertEquals(AiRole.USER, userTurn.role());
        assertTrue(userTurn.user());
        assertTrue(userTurn.hasImage());
        assertArrayEquals(userImg, userTurn.imageBytes());

        AgentTurnView toolTurn = view.turns().get(1);
        assertEquals(AiRole.TOOL, toolTurn.role());
        assertTrue(toolTurn.isTool());
        assertFalse(toolTurn.user());
        assertTrue(toolTurn.hasImage());
        assertArrayEquals(toolImg, toolTurn.imageBytes());

        AgentTurnView assistantTurn = view.turns().get(2);
        assertEquals(AiRole.ASSISTANT, assistantTurn.role());
        assertEquals("这是一个水杯", assistantTurn.text());
    }

    @Test
    public void mapRealtimeMergesLiveUserTextIntoPendingImageOnlyUserTurn() {
        byte[] userImg = new byte[]{10, 20, 30};
        AgentMessage imageOnlyUser = new AgentMessage(
                "m_u_img", AgentMessage.Role.USER,
                List.of(new ContentPart.Image(userImg, "image/jpeg", 200L)),
                AgentMessage.Status.COMPLETE, "yobot", null,
                AgentUsage.EMPTY, null, AgentMessage.FinishReason.STOP, 200L, 200L);

        AgentSessionSnapshot snap = snapshot(List.of(imageOnlyUser), "帮我看看这是", null);
        AgentRealtimeView view = AgentValueMapper.mapRealtime(snap);

        assertEquals(1, view.turns().size());
        AgentTurnView merged = view.turns().get(0);
        assertEquals("m_u_img", merged.id());
        assertEquals(AiRole.USER, merged.role());
        assertEquals("帮我看看这是", merged.text());
        assertFalse(merged.finalTranscript());
        assertTrue(merged.hasImage());
        assertArrayEquals(userImg, merged.imageBytes());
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
