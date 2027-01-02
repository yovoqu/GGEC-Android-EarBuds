package com.ggec.iot.ui.ai.chat;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.domain.ai.agent.AgentActivityView;
import com.ggec.iot.domain.ai.agent.AgentDualBrainView;
import com.ggec.iot.domain.ai.agent.AgentTextView;
import com.ggec.iot.domain.ai.model.AiChatPreferences;
import com.ggec.iot.domain.ai.model.AiConversation;
import com.ggec.iot.domain.ai.model.AiFinishReason;
import com.ggec.iot.domain.ai.model.AiMessage;
import com.ggec.iot.domain.ai.model.AiMessageOrigin;
import com.ggec.iot.domain.ai.model.AiMessageStatus;
import com.ggec.iot.domain.ai.model.AiRole;

import org.junit.Test;

import java.util.List;
import java.util.Map;

public final class AiChatUiMapperProvenanceTest {

    @Test
    public void proactiveCompanionAndSystem2InsightAreNeverRegeneratableEvenWhenLast() {
        AiChatUiMapper mapper = new AiChatUiMapper();
        AiMessage user = AiMessage.user("u1", "你好", 10L);

        AiMessage proactiveLast = new AiMessage(
                "p1", AiRole.ASSISTANT, "前方有台阶，注意脚下", null, AiMessageStatus.COMPLETE,
                null, AiFinishReason.STOP, "proactive:visual", 20L, 120L, null,
                new byte[]{1, 2, 3}, "image/jpeg", null, AiMessageOrigin.PROACTIVE_COMPANION);
        AiChatUiState proactiveUi = mapper.map(readyView(List.of(user, proactiveLast)), Map.of());
        AiMessageUi proactiveItem = proactiveUi.messages().get(1);
        assertEquals(AiMessageOrigin.PROACTIVE_COMPANION, proactiveItem.origin());
        assertFalse("PROACTIVE_COMPANION must never be regeneratable", proactiveItem.canRegenerate());
        assertFalse(proactiveItem.canContinue());
        assertEquals("", proactiveItem.modelLabel());

        AiMessage insightLast = new AiMessage(
                "s1", AiRole.ASSISTANT, "深度分析结论如下", null, AiMessageStatus.COMPLETE,
                null, AiFinishReason.LENGTH, "System 2 Reasoner", 30L, 500L, null,
                null, null, null, AiMessageOrigin.SYSTEM2_INSIGHT);
        AiChatUiState insightUi = mapper.map(readyView(List.of(user, insightLast)), Map.of());
        AiMessageUi insightItem = insightUi.messages().get(1);
        assertEquals(AiMessageOrigin.SYSTEM2_INSIGHT, insightItem.origin());
        assertFalse("SYSTEM2_INSIGHT must never be regeneratable", insightItem.canRegenerate());
        assertFalse("SYSTEM2_INSIGHT must never show continue button", insightItem.canContinue());
        assertEquals("", insightItem.modelLabel());

        AiMessage conversationLast = new AiMessage(
                "a1", AiRole.ASSISTANT, "正常对话回复", null, AiMessageStatus.COMPLETE,
                null, AiFinishReason.STOP, "Qwen", 40L, 180L, null,
                null, null, null, AiMessageOrigin.CONVERSATION);
        AiChatUiState conversationUi = mapper.map(readyView(List.of(user, conversationLast)), Map.of());
        AiMessageUi conversationItem = conversationUi.messages().get(1);
        assertEquals(AiMessageOrigin.CONVERSATION, conversationItem.origin());
        assertTrue("Last CONVERSATION assistant message must remain regeneratable",
                conversationItem.canRegenerate());
        assertEquals("Qwen", conversationItem.modelLabel());
    }

    @Test
    public void sanitizesLegacyInternalModelLabelsOnRestoredMessages() {
        AiChatUiMapper mapper = new AiChatUiMapper();
        AiMessage legacyProactive = new AiMessage(
                "m1", AiRole.ASSISTANT, "旧版主动提醒", null, AiMessageStatus.COMPLETE,
                null, AiFinishReason.STOP, "proactive:camera_scene", 10L, 50L, null,
                null, null, null, AiMessageOrigin.CONVERSATION);
        AiMessage legacyReasoner = new AiMessage(
                "m2", AiRole.ASSISTANT, "旧版慢脑回复", null, AiMessageStatus.COMPLETE,
                null, AiFinishReason.STOP, "System 2 Reasoner", 20L, 80L, null,
                null, null, null, AiMessageOrigin.CONVERSATION);

        AiChatUiState ui = mapper.map(readyView(List.of(legacyProactive, legacyReasoner)), Map.of());
        assertEquals("", ui.messages().get(0).modelLabel());
        assertEquals("", ui.messages().get(1).modelLabel());
    }

    @Test
    public void aiMessageUiDefensiveCopiesImageBytesAndTracksOriginInEquality() {
        byte[] source = new byte[]{5, 6, 7};
        AiMessageUi proactive = new AiMessageUi(
                "m1", AiRole.ASSISTANT, false, "提醒", null, false, false,
                AiMessageUi.Notice.NONE, null, "", 10L, 0, false, false, true,
                source, "image/jpeg", null, AiMessageOrigin.PROACTIVE_COMPANION);
        source[0] = 99;

        byte[] read1 = proactive.imageBytes();
        assertArrayEquals(new byte[]{5, 6, 7}, read1);
        read1[1] = 88;
        byte[] read2 = proactive.imageBytes();
        assertNotSame(read1, read2);
        assertArrayEquals("Mutating returned imageBytes must not affect AiMessageUi internal state",
                new byte[]{5, 6, 7}, read2);

        AiMessageUi conversationSameFields = new AiMessageUi(
                "m1", AiRole.ASSISTANT, false, "提醒", null, false, false,
                AiMessageUi.Notice.NONE, null, "", 10L, 0, false, false, true,
                new byte[]{5, 6, 7}, "image/jpeg", null, AiMessageOrigin.CONVERSATION);
        assertNotEquals("Origin must participate in AiMessageUi equality", proactive, conversationSameFields);
    }

    private static AgentTextView readyView(List<AiMessage> messages) {
        AiConversation conversation = new AiConversation("conv_prov", "溯源测试", 1L, 100L, messages);
        return new AgentTextView(
                true, conversation, null, AgentTextView.Readiness.READY,
                false, false, true, AiChatPreferences.DEFAULT,
                1, AgentActivityView.IDLE, AgentDualBrainView.EMPTY);
    }
}
