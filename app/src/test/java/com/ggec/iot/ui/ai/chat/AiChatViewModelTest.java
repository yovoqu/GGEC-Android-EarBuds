package com.ggec.iot.ui.ai.chat;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import androidx.arch.core.executor.testing.InstantTaskExecutorRule;

import com.ggec.iot.domain.ai.agent.AgentTextChatSnapshot;
import com.ggec.iot.domain.ai.agent.AgentTextView;
import com.ggec.iot.domain.ai.model.AiChatPreferences;
import com.ggec.iot.domain.ai.model.AiConversation;
import com.ggec.iot.domain.ai.model.AiMessage;
import com.ggec.iot.testing.ai.FakeAgentPorts;

import org.junit.Rule;
import org.junit.Test;

import java.util.List;

public final class AiChatViewModelTest {

    @Rule
    public final InstantTaskExecutorRule tasks = new InstantTaskExecutorRule();

    @Test
    public void delegatesActionsAndTracksDraftInsideUiState() {
        FakeAgentPorts ports = new FakeAgentPorts();
        AiChatViewModel vm = new AiChatViewModel(ports, ports, new AiChatUiMapper());

        assertTrue(ports.log.contains("startTextChat"));

        vm.setDraft("草稿内容");
        assertEquals("草稿内容", vm.uiState().getValue().draft());
        assertEquals("草稿内容", vm.draft());

        vm.send("你好");
        assertEquals("", vm.uiState().getValue().draft());
        vm.stop();
        vm.regenerate();
        vm.continueGeneration();
        vm.deleteMessage("m1");
        vm.newConversation();

        assertTrue(ports.log.contains("sendText:你好"));
        assertTrue(ports.log.contains("stopText"));
        assertTrue(ports.log.contains("regenerateText"));
        assertTrue(ports.log.contains("continueText"));
        assertTrue(ports.log.contains("deleteMessage:m1"));
        assertTrue(ports.log.contains("newTextConversation"));

        AiConversation conv = new AiConversation("c1", "测试", 10L, 20L,
                List.of(AiMessage.user("u1", "你好", 10L)));
        AgentTextView textView = new AgentTextView(
                true, conv, null, AgentTextView.Readiness.READY, false, false, true,
                AiChatPreferences.DEFAULT, 1);
        ports.setTextChatSnapshot(new AgentTextChatSnapshot(textView, List.of(), 1L));

        assertEquals(1, vm.uiState().getValue().messages().size());
        assertEquals("你好", vm.uiState().getValue().messages().get(0).text());
    }
}
