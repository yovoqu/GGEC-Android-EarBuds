package com.ggec.iot.ui.ai.orb;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.domain.ai.agent.AgentRealtimeSnapshot;
import com.ggec.iot.domain.ai.agent.AgentRealtimeView;
import com.ggec.iot.domain.ai.agent.AgentUiActivity;
import com.ggec.iot.domain.ai.voice.VoiceDuplex;

import org.junit.Test;

import java.util.List;

public final class OrbUiMapperTest {

    @Test
    public void silentObservingShowsNoBubble() {
        AgentRealtimeSnapshot snap = snapshot(AgentUiActivity.OBSERVING, null, null);
        OrbUiState ui = OrbUiMapper.map(
                snap, false, false, true, null, null,
                "connecting", "listening", "thinking", "error");
        assertEquals(OrbVisualState.AMBIENT_IDLE, ui.visualState());
        assertFalse(ui.userBubbleVisible());
        assertFalse(ui.assistantBubbleVisible());
        assertFalse(ui.anyBubbleVisible());
    }

    @Test
    public void speakingShowsBothBubblesWhenEnabledAndOnlyAssistantWhenDisabled() {
        AgentRealtimeSnapshot snap = snapshot(
                AgentUiActivity.SPEAKING, "今天天气怎么样", "今天晴朗，气温22度。");

        OrbUiState both = OrbUiMapper.map(
                snap, false, false, true, null, null,
                "connecting", "listening", "thinking", "error");
        assertTrue(both.userBubbleVisible());
        assertEquals("今天天气怎么样", both.userBubbleText());
        assertTrue(both.assistantBubbleVisible());
        assertEquals("今天晴朗，气温22度。", both.assistantBubbleText());

        OrbUiState assistantOnly = OrbUiMapper.map(
                snap, false, false, false, null, null,
                "connecting", "listening", "thinking", "error");
        assertFalse(assistantOnly.userBubbleVisible());
        assertNull(assistantOnly.userBubbleText());
        assertTrue(assistantOnly.assistantBubbleVisible());
        assertEquals("今天晴朗，气温22度。", assistantOnly.assistantBubbleText());
    }

    @Test
    public void observingKeepsHeldReplyUntilAutoHide() {
        AgentRealtimeSnapshot snap = snapshot(AgentUiActivity.OBSERVING, null, null);
        OrbUiState held = OrbUiMapper.map(
                snap, false, false, true, "上一句提问", "刚刚播报完的回复",
                "connecting", "listening", "thinking", "error");
        assertTrue(held.userBubbleVisible());
        assertEquals("上一句提问", held.userBubbleText());
        assertTrue(held.assistantBubbleVisible());
        assertEquals("刚刚播报完的回复", held.assistantBubbleText());

        OrbUiState dismissed = OrbUiMapper.map(
                snap, false, true, true, "上一句提问", "刚刚播报完的回复",
                "connecting", "listening", "thinking", "error");
        assertFalse(dismissed.anyBubbleVisible());
    }

    private static AgentRealtimeSnapshot snapshot(
            AgentUiActivity activity, String userText, String assistantText) {
        AgentRealtimeView view = new AgentRealtimeView(
                "rt_1", "agent.companion.proactive", activity, true, "gpt-realtime",
                VoiceDuplex.FULL_DUPLEX, false, false, false, true, 0.2f,
                userText, assistantText, List.of(), null, null, 1_000L);
        return new AgentRealtimeSnapshot(true, true, view, 1L);
    }
}
