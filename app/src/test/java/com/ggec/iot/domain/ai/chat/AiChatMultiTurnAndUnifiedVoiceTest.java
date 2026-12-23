package com.ggec.iot.domain.ai.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.domain.ai.model.AiFinishReason;
import com.ggec.iot.domain.ai.model.AiMessage;
import com.ggec.iot.domain.ai.model.AiRole;
import com.ggec.iot.domain.ai.port.AiChatResult;
import com.ggec.iot.domain.ai.port.AiChatTurn;
import com.ggec.iot.domain.ai.voice.AiVoiceSnapshot;
import com.ggec.iot.testing.ai.AiFixtures;
import com.ggec.iot.testing.ai.ManualClock;
import com.ggec.iot.testing.ai.MemoryConversationRepository;
import com.ggec.iot.testing.ai.MemorySettingsRepository;
import com.ggec.iot.testing.ai.QueueExecutor;
import com.ggec.iot.testing.ai.ScriptedChatGateway;

import org.junit.Test;

import java.util.List;

public final class AiChatMultiTurnAndUnifiedVoiceTest {

    @Test
    public void continueGenerationAppendsToLengthTruncatedAssistantReply() {
        MemorySettingsRepository settings = new MemorySettingsRepository(AiFixtures.readySettings());
        MemoryConversationRepository conversations = new MemoryConversationRepository();
        ScriptedChatGateway gateway = new ScriptedChatGateway();
        ManualClock clock = new ManualClock();
        QueueExecutor executor = new QueueExecutor();

        AiChatSession session = new AiChatSession(
                settings, conversations, gateway, clock, clock, executor);
        session.start();
        executor.drain();

        session.send("写一首长诗");
        executor.drain();
        gateway.lastListener().onText("第一段");
        gateway.lastListener().onComplete(new AiChatResult("第一段", null, AiFinishReason.LENGTH, null));
        executor.drain();

        assertEquals(AiFinishReason.LENGTH, session.state().conversation().messages().get(1).finishReason());

        session.continueGeneration();
        executor.drain();
        gateway.lastListener().onText("，第二段。");
        gateway.lastListener().onComplete(new AiChatResult("，第二段。", null, AiFinishReason.STOP, null));
        executor.drain();

        List<AiMessage> messages = session.state().conversation().messages();
        assertEquals(2, messages.size());
        assertEquals("第一段，第二段。", messages.get(1).text());
        assertEquals(AiFinishReason.STOP, messages.get(1).finishReason());
    }

    @Test
    public void editAndResendBranchesFromSelectedUserMessage() {
        MemorySettingsRepository settings = new MemorySettingsRepository(AiFixtures.readySettings());
        MemoryConversationRepository conversations = new MemoryConversationRepository();
        ScriptedChatGateway gateway = new ScriptedChatGateway();
        ManualClock clock = new ManualClock();
        QueueExecutor executor = new QueueExecutor();

        AiChatSession session = new AiChatSession(
                settings, conversations, gateway, clock, clock, executor);
        session.start();
        executor.drain();

        session.send("原问题1");
        executor.drain();
        gateway.lastListener().onText("原回答1");
        gateway.lastListener().onComplete(new AiChatResult("原回答1", null, AiFinishReason.STOP, null));
        executor.drain();

        session.send("原问题2");
        executor.drain();
        gateway.lastListener().onText("原回答2");
        gateway.lastListener().onComplete(new AiChatResult("原回答2", null, AiFinishReason.STOP, null));
        executor.drain();

        String firstUserId = session.state().conversation().messages().get(0).id();
        session.editAndResend(firstUserId, "修改后的问题1");
        executor.drain();
        gateway.lastListener().onText("新回答1");
        gateway.lastListener().onComplete(new AiChatResult("新回答1", null, AiFinishReason.STOP, null));
        executor.drain();

        List<AiMessage> messages = session.state().conversation().messages();
        assertEquals(2, messages.size());
        assertEquals("修改后的问题1", messages.get(0).text());
        assertEquals("新回答1", messages.get(1).text());
    }

    @Test
    public void importVoiceTurnsPersistsIntoUnifiedConversationAndFeedsVoiceContext() {
        MemorySettingsRepository settings = new MemorySettingsRepository(AiFixtures.readySettings());
        MemoryConversationRepository conversations = new MemoryConversationRepository();
        ScriptedChatGateway gateway = new ScriptedChatGateway();
        ManualClock clock = new ManualClock();
        QueueExecutor executor = new QueueExecutor();

        AiChatSession session = new AiChatSession(
                settings, conversations, gateway, clock, clock, executor);
        session.start();
        executor.drain();

        session.importVoiceTurns(List.of(
                new AiVoiceSnapshot.Turn("u1", true, "今天天气怎么样", true, 2_100L),
                new AiVoiceSnapshot.Turn("a1", false, "今天晴朗微风", true, 2_200L)
        ), "gpt-realtime");
        executor.drain();

        List<AiMessage> saved = session.state().conversation().messages();
        assertEquals(2, saved.size());
        assertEquals("今天天气怎么样", saved.get(0).text());
        assertEquals("今天晴朗微风", saved.get(1).text());
        assertEquals("gpt-realtime", saved.get(1).modelLabel());
        assertTrue(conversations.find(session.state().conversation().id()).isPresent());

        List<AiChatTurn> context = session.recentVoiceContext(8);
        assertEquals(2, context.size());
        assertEquals(AiRole.USER, context.get(0).role());
        assertEquals(AiRole.ASSISTANT, context.get(1).role());
    }
}
