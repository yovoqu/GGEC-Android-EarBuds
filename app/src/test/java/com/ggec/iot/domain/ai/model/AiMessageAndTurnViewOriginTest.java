package com.ggec.iot.domain.ai.model;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotSame;

import com.ggec.iot.domain.ai.agent.AgentTurnView;

import org.junit.Test;

public final class AiMessageAndTurnViewOriginTest {

    @Test
    public void aiMessageDefaultsOriginByRoleAndPreservesExplicitOriginAcrossTransformations() {
        AiMessage user = AiMessage.user("u1", "hello", 100L);
        assertEquals(AiMessageOrigin.CONVERSATION, user.origin());

        AiMessage tool = new AiMessage(
                "t1", AiRole.TOOL, "", null, AiMessageStatus.COMPLETE, null,
                AiFinishReason.STOP, null, 100L, 10L, null, null, null, null);
        assertEquals(AiMessageOrigin.TOOL_EXECUTION, tool.origin());

        AiMessage proactive = new AiMessage(
                "p1", AiRole.ASSISTANT, "前方有障碍物", null, AiMessageStatus.COMPLETE, null,
                AiFinishReason.STOP, "Qwen", 200L, 15L, null, new byte[]{1, 2}, "image/jpeg", null,
                AiMessageOrigin.PROACTIVE_COMPANION);
        assertEquals(AiMessageOrigin.PROACTIVE_COMPANION, proactive.origin());
        assertEquals(AiMessageOrigin.PROACTIVE_COMPANION, proactive.appendText("！").origin());

        AiMessage conversationSameText = new AiMessage(
                "p1", AiRole.ASSISTANT, "前方有障碍物", null, AiMessageStatus.COMPLETE, null,
                AiFinishReason.STOP, "Qwen", 200L, 15L, null, new byte[]{1, 2}, "image/jpeg", null,
                AiMessageOrigin.CONVERSATION);
        assertNotEquals("Origin must participate in AiMessage equality", proactive, conversationSameText);
    }

    @Test
    public void agentTurnViewDefensiveCopiesImageBytesAndTracksOriginInEquality() {
        byte[] source = new byte[]{10, 20, 30};
        AgentTurnView proactiveTurn = new AgentTurnView(
                "rt1", AiRole.ASSISTANT, false, "提醒你记得带伞", true,
                source, "image/jpeg", null, AiMessageOrigin.PROACTIVE_COMPANION);
        source[0] = 99;

        byte[] read1 = proactiveTurn.imageBytes();
        assertArrayEquals(new byte[]{10, 20, 30}, read1);
        read1[1] = 88;
        byte[] read2 = proactiveTurn.imageBytes();
        assertNotSame(read1, read2);
        assertArrayEquals("Mutating returned array must not mutate AgentTurnView internal buffer",
                new byte[]{10, 20, 30}, read2);

        AgentTurnView conversationTurn = new AgentTurnView(
                "rt1", AiRole.ASSISTANT, false, "提醒你记得带伞", true,
                new byte[]{10, 20, 30}, "image/jpeg", null, AiMessageOrigin.CONVERSATION);
        assertNotEquals("Origin must participate in AgentTurnView equality", proactiveTurn, conversationTurn);

        AgentTurnView defaultToolTurn = new AgentTurnView(
                "rt_t1", AiRole.TOOL, false, "", true, null, null, null);
        assertEquals(AiMessageOrigin.TOOL_EXECUTION, defaultToolTurn.origin());
    }
}
