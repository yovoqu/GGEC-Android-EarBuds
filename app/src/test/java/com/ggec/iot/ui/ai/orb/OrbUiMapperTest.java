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
    public void silentListeningShowsNoBubbleAndVisualStreamSwitchesToVisualObserving() {
        AgentRealtimeSnapshot audioOnly = snapshot(AgentUiActivity.SILENT_LISTENING, false, null, null);
        OrbUiState ui = OrbUiMapper.map(
                audioOnly, false, false, true, null, null,
                "connecting", "listening", "thinking", "error");
        assertEquals(OrbVisualState.SILENT_LISTENING, ui.visualState());
        assertFalse(ui.userBubbleVisible());
        assertFalse(ui.assistantBubbleVisible());
        assertFalse(ui.anyBubbleVisible());

        AgentRealtimeSnapshot withVideo = snapshot(AgentUiActivity.SILENT_LISTENING, true, null, null);
        OrbUiState uiVideo = OrbUiMapper.map(
                withVideo, false, false, true, null, null,
                "connecting", "listening", "thinking", "error");
        assertEquals(OrbVisualState.VISUAL_OBSERVING, uiVideo.visualState());
    }

    @Test
    public void speakingShowsBothBubblesWhenEnabledAndOnlyAssistantWhenDisabled() {
        AgentRealtimeSnapshot snap = snapshot(
                AgentUiActivity.SPEAKING, false, "今天天气怎么样", "今天晴朗，气温22度。");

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
    public void silentListeningKeepsHeldReplyUntilAutoHide() {
        AgentRealtimeSnapshot snap = snapshot(AgentUiActivity.SILENT_LISTENING, false, null, null);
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

    @Test
    public void separatesConnectedReadyAndOfflineWakeupStandbyVisually() {
        OrbUiState connectedReady = OrbUiMapper.map(
                snapshot(AgentUiActivity.CONNECTED_READY, false, null, null),
                false, false, true, null, null, "connecting", "listening", "thinking", "error");
        assertEquals(OrbVisualState.CONNECTED_READY, connectedReady.visualState());

        OrbUiState wakeupStandby = OrbUiMapper.map(
                snapshot(AgentUiActivity.STANDBY, false, null, null),
                false, false, true, null, null, "connecting", "listening", "thinking", "error");
        assertEquals(OrbVisualState.WAKEUP_STANDBY, wakeupStandby.visualState());
    }

    @Test
    public void separatesPausedFromMutedAndNeverLetsMutedOverrideSpeakingOrThinking() {
        AgentRealtimeView pausedView = new AgentRealtimeView(
                "rt_1", "agent.yobot",
                com.ggec.iot.domain.ai.agent.AgentRealtimeMode.AMBIENT_COMPANION,
                AgentUiActivity.PAUSED,
                com.ggec.iot.domain.ai.bot.BotVisualState.PAUSED,
                true, true, true, "gpt-realtime", null,
                VoiceDuplex.FULL_DUPLEX, false, false, false, true, 0f,
                null, null, List.of(), null, null, 1_000L, null);
        OrbUiState pausedUi = OrbUiMapper.map(
                new AgentRealtimeSnapshot(true, true, pausedView, 1L),
                false, false, true, null, null, "connecting", "listening", "thinking", "error");
        assertEquals(OrbVisualState.PAUSED, pausedUi.visualState());
        assertTrue(pausedUi.paused());

        AgentRealtimeView mutedSpeakingView = new AgentRealtimeView(
                "rt_1", "agent.yobot",
                com.ggec.iot.domain.ai.agent.AgentRealtimeMode.INTERACTIVE_CALL,
                AgentUiActivity.SPEAKING,
                com.ggec.iot.domain.ai.bot.BotVisualState.SPEAKING,
                true, true, false, "gpt-realtime", null,
                VoiceDuplex.FULL_DUPLEX, true, false, false, false, 0f,
                null, "正在为您回答", List.of(), null, null, 1_000L, null);
        OrbUiState mutedSpeakingUi = OrbUiMapper.map(
                new AgentRealtimeSnapshot(true, true, mutedSpeakingView, 1L),
                false, false, true, null, null, "connecting", "listening", "thinking", "error");
        assertEquals(OrbVisualState.SPEAKING, mutedSpeakingUi.visualState());
        assertTrue(mutedSpeakingUi.muted());
        assertTrue(mutedSpeakingUi.assistantBubbleVisible());

        // LISTENING 高于 MUTED：即使 muted=true，显式聆听/用户发声也不得被 MUTED 覆盖
        AgentRealtimeView mutedListeningView = new AgentRealtimeView(
                "rt_1", "agent.yobot",
                com.ggec.iot.domain.ai.agent.AgentRealtimeMode.TOUCH_TO_TALK,
                AgentUiActivity.LISTENING,
                com.ggec.iot.domain.ai.bot.BotVisualState.LISTENING,
                true, true, false, "gpt-realtime", null,
                VoiceDuplex.HALF_DUPLEX, true, false, true, false, 0.5f,
                "你好", null, List.of(), null, null, 1_000L, null);
        OrbUiState mutedListeningUi = OrbUiMapper.map(
                new AgentRealtimeSnapshot(true, true, mutedListeningView, 1L),
                false, false, true, null, null, "connecting", "listening", "thinking", "error");
        assertEquals(OrbVisualState.LISTENING_ACTIVE, mutedListeningUi.visualState());

        // ERROR 与 SUSPENDED 高于 PAUSED 与 MUTED
        AgentRealtimeView errorPausedView = new AgentRealtimeView(
                "rt_1", "agent.yobot",
                com.ggec.iot.domain.ai.agent.AgentRealtimeMode.AMBIENT_COMPANION,
                AgentUiActivity.ERROR,
                com.ggec.iot.domain.ai.bot.BotVisualState.ERROR,
                false, false, true, "gpt-realtime", null,
                VoiceDuplex.FULL_DUPLEX, true, false, false, true, 0f,
                null, null, List.of(), null, null, 1_000L, null);
        OrbUiState errorPausedUi = OrbUiMapper.map(
                new AgentRealtimeSnapshot(true, true, errorPausedView, 1L),
                false, false, true, null, null, "connecting", "listening", "thinking", "error");
        assertEquals(OrbVisualState.ERROR, errorPausedUi.visualState());
    }

    private static AgentRealtimeSnapshot snapshot(
            AgentUiActivity activity, boolean hasVideo, String userText, String assistantText) {
        AgentRealtimeView view = new AgentRealtimeView(
                "rt_1", "agent.yobot",
                com.ggec.iot.domain.ai.agent.AgentRealtimeMode.AMBIENT_COMPANION,
                activity,
                com.ggec.iot.domain.ai.bot.BotVisualState.OBSERVING,
                true, true, false, "qwen3.8-omni-flash-realtime", null,
                VoiceDuplex.FULL_DUPLEX, false, hasVideo, false, true, 0.2f,
                userText, assistantText, List.of(), null, null, 1_000L, null);
        return new AgentRealtimeSnapshot(true, true, view, 1L);
    }
}
