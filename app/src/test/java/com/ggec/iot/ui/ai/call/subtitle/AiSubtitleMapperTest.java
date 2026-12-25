package com.ggec.iot.ui.ai.call.subtitle;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.domain.ai.agent.AgentTurnView;

import org.junit.Test;

import java.util.List;

public final class AiSubtitleMapperTest {

    @Test
    public void filtersEmptyTurnsAndMapsUserAndAssistant() {
        List<AgentTurnView> turns = List.of(
                new AgentTurnView("1", true, "   ", true, null, null),
                new AgentTurnView("2", true, "  你好世界  ", true, null, null),
                new AgentTurnView("3", false, " 正在思考 ", false, null, null),
                new AgentTurnView("4", true, "", true, new byte[]{1, 2, 3}, "image/jpeg")
        );

        List<AiSubtitleItem> items = AiSubtitleMapper.fromAgentTurns(turns);

        assertEquals(3, items.size());
        assertEquals(AiSubtitleItem.Speaker.USER, items.get(0).speaker());
        assertEquals("你好世界", items.get(0).text());
        assertTrue(items.get(0).isFinal());

        assertEquals(AiSubtitleItem.Speaker.AI, items.get(1).speaker());
        assertEquals("正在思考 ", items.get(1).text());
        assertFalse(items.get(1).isFinal());

        assertTrue(items.get(2).hasImage());
        assertEquals("image/jpeg", items.get(2).imageMimeType());
    }
}
