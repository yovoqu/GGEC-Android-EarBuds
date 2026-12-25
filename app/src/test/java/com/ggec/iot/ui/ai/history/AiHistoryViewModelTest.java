package com.ggec.iot.ui.ai.history;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import androidx.arch.core.executor.testing.InstantTaskExecutorRule;

import com.ggec.iot.domain.ai.agent.AgentTextChatSnapshot;
import com.ggec.iot.domain.ai.agent.AgentTextView;
import com.ggec.iot.domain.ai.model.AiConversationSummary;
import com.ggec.iot.testing.ai.FakeAgentPorts;

import org.junit.Rule;
import org.junit.Test;

import java.time.ZoneOffset;
import java.util.List;

public final class AiHistoryViewModelTest {

    @Rule
    public final InstantTaskExecutorRule tasks = new InstantTaskExecutorRule();

    @Test
    public void mapsHistorySummariesAndForwardsMutations() {
        FakeAgentPorts ports = new FakeAgentPorts();
        AiConversationSummary s1 = new AiConversationSummary("c1", "第一段对话", 1_700_000_000_000L, 2, "你好");
        ports.setTextChatSnapshot(new AgentTextChatSnapshot(AgentTextView.EMPTY, List.of(s1), 1L));

        AiHistoryViewModel vm = new AiHistoryViewModel(
                ports, () -> 1_700_000_000_000L, new AiHistoryUiMapper(), ZoneOffset.UTC);
        vm.start();

        assertEquals(1, vm.uiState().getValue().items().size());
        assertEquals("c1", vm.uiState().getValue().items().get(0).id());

        vm.rename("c1", "新标题");
        vm.delete("c1");
        vm.clearAll();

        assertTrue(ports.log.contains("renameTextConversation:c1:新标题"));
        assertTrue(ports.log.contains("deleteTextConversation:c1"));
        assertTrue(ports.log.contains("clearAllTextConversations"));
    }
}
