package com.ggec.iot.ui.ai.orb;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.domain.ai.agent.AgentRealtimeMode;
import com.ggec.iot.domain.ai.agent.AgentRealtimeSnapshot;
import com.ggec.iot.domain.ai.agent.AgentRealtimeView;
import com.ggec.iot.domain.ai.agent.AgentUiActivity;
import com.ggec.iot.domain.ai.bot.BotVisualState;
import com.ggec.iot.domain.ai.voice.VoiceTurnPolicy;

import org.junit.Test;

import java.util.List;

public final class OrbUiMapperTest {

    private static final OrbBubbleStateMachine.StatusHints HINTS =
            new OrbBubbleStateMachine.StatusHints("connecting", "listening", "thinking", "error");

    @Test
    public void silentListeningShowsNoBubbleAndVisualStreamSwitchesToVisualObserving() {
        OrbBubbleStateMachine fsm = new OrbBubbleStateMachine();
        AgentRealtimeSnapshot audioOnly = snapshot(AgentUiActivity.SILENT_LISTENING, false, null, null);
        OrbUiState ui = OrbUiMapper.map(audioOnly, false, fsm.update(audioOnly, false, true, 1_000L, HINTS));
        assertEquals(OrbVisualState.SILENT_LISTENING, ui.visualState());
        assertFalse(ui.userBubbleVisible());
        assertFalse(ui.assistantBubbleVisible());
        assertFalse(ui.anyBubbleVisible());

        AgentRealtimeSnapshot withVideo = snapshot(AgentUiActivity.SILENT_LISTENING, true, null, null);
        OrbUiState uiVideo = OrbUiMapper.map(withVideo, false, fsm.update(withVideo, false, true, 1_100L, HINTS));
        assertEquals(OrbVisualState.VISUAL_OBSERVING, uiVideo.visualState());
    }

    @Test
    public void speakingShowsBothBubblesWhenEnabledAndOnlyAssistantWhenDisabled() {
        AgentRealtimeSnapshot snap = snapshot(
                AgentUiActivity.SPEAKING, false, "今天天气怎么样", "今天晴朗，气温22度。");

        OrbBubbleStateMachine fsmBoth = new OrbBubbleStateMachine();
        OrbUiState both = OrbUiMapper.map(snap, false, fsmBoth.update(snap, false, true, 1_000L, HINTS));
        assertTrue(both.userBubbleVisible());
        assertEquals("今天天气怎么样", both.userBubbleText());
        assertTrue(both.assistantBubbleVisible());
        assertEquals("今天晴朗，气温22度。", both.assistantBubbleText());

        OrbBubbleStateMachine fsmAssistantOnly = new OrbBubbleStateMachine();
        OrbUiState assistantOnly = OrbUiMapper.map(
                snap, false, fsmAssistantOnly.update(snap, false, false, 1_000L, HINTS));
        assertFalse(assistantOnly.userBubbleVisible());
        assertNull(assistantOnly.userBubbleText());
        assertTrue(assistantOnly.assistantBubbleVisible());
        assertEquals("今天晴朗，气温22度。", assistantOnly.assistantBubbleText());
    }

    @Test
    public void silentListeningKeepsHeldReplyUntilAutoHide() {
        OrbBubbleStateMachine fsm = new OrbBubbleStateMachine();
        AgentRealtimeSnapshot speaking = snapshot(
                AgentUiActivity.SPEAKING, false, "上一句提问", "刚刚播报完的回复");
        fsm.update(speaking, false, true, 1_000L, HINTS);

        AgentRealtimeSnapshot settled = snapshot(AgentUiActivity.SILENT_LISTENING, false, null, null);
        OrbUiState held = OrbUiMapper.map(settled, false, fsm.update(settled, false, true, 2_000L, HINTS));
        assertTrue(held.userBubbleVisible());
        assertEquals("上一句提问", held.userBubbleText());
        assertTrue(held.assistantBubbleVisible());
        assertEquals("刚刚播报完的回复", held.assistantBubbleText());

        OrbUiState expired = OrbUiMapper.map(
                settled, false, fsm.update(settled, false, true, 2_000L + OrbBubbleStateMachine.HOLD_REPLY_TTL_MS, HINTS));
        assertFalse(expired.anyBubbleVisible());
    }

    @Test
    public void separatesConnectedReadyAndOfflineWakeupStandbyVisually() {
        OrbUiState connectedReady = OrbUiMapper.map(
                snapshot(AgentUiActivity.CONNECTED_READY, false, null, null),
                false, OrbBubbleStateMachine.BubbleContent.EMPTY);
        assertEquals(OrbVisualState.CONNECTED_READY, connectedReady.visualState());

        OrbUiState wakeupStandby = OrbUiMapper.map(
                snapshot(AgentUiActivity.STANDBY, false, null, null),
                false, OrbBubbleStateMachine.BubbleContent.EMPTY);
        assertEquals(OrbVisualState.WAKEUP_STANDBY, wakeupStandby.visualState());
    }

    @Test
    public void separatesPausedFromMutedAndNeverLetsMutedOverrideSpeakingOrThinking() {
        AgentRealtimeView pausedView = new AgentRealtimeView(
                "rt_1", "agent.companion",
                AgentRealtimeMode.AMBIENT_COMPANION,
                AgentUiActivity.PAUSED,
                BotVisualState.PAUSED,
                true, true, true, "gpt-realtime", null,
                VoiceTurnPolicy.BARGE_IN, false, false, false, true, 0f,
                null, null, List.of(), null, null, 1_000L, null);
        OrbUiState pausedUi = OrbUiMapper.map(
                new AgentRealtimeSnapshot(true, true, pausedView, 1L),
                false, OrbBubbleStateMachine.BubbleContent.EMPTY);
        assertEquals(OrbVisualState.PAUSED, pausedUi.visualState());
        assertTrue(pausedUi.paused());

        AgentRealtimeView mutedSpeakingView = new AgentRealtimeView(
                "rt_1", "agent.companion",
                AgentRealtimeMode.INTERACTIVE_CALL,
                AgentUiActivity.SPEAKING,
                BotVisualState.SPEAKING,
                true, true, false, "gpt-realtime", null,
                VoiceTurnPolicy.BARGE_IN, true, false, false, false, 0f,
                null, "正在为您回答", List.of(), null, null, 1_000L, null);
        OrbBubbleStateMachine speakingFsm = new OrbBubbleStateMachine();
        AgentRealtimeSnapshot mutedSpeakingSnap = new AgentRealtimeSnapshot(true, true, mutedSpeakingView, 1L);
        OrbUiState mutedSpeakingUi = OrbUiMapper.map(
                mutedSpeakingSnap, false, speakingFsm.update(mutedSpeakingSnap, false, true, 1_000L, HINTS));
        assertEquals(OrbVisualState.SPEAKING, mutedSpeakingUi.visualState());
        assertTrue(mutedSpeakingUi.muted());
        assertTrue(mutedSpeakingUi.assistantBubbleVisible());

        // LISTENING 高于 MUTED：即使 muted=true，显式聆听/用户发声也不得被 MUTED 覆盖
        AgentRealtimeView mutedListeningView = new AgentRealtimeView(
                "rt_1", "agent.companion",
                AgentRealtimeMode.TOUCH_TO_TALK,
                AgentUiActivity.LISTENING,
                BotVisualState.LISTENING,
                true, true, false, "gpt-realtime", null,
                VoiceTurnPolicy.TURN_BY_TURN, true, false, true, false, 0.5f,
                "你好", null, List.of(), null, null, 1_000L, null);
        OrbUiState mutedListeningUi = OrbUiMapper.map(
                new AgentRealtimeSnapshot(true, true, mutedListeningView, 1L),
                false, OrbBubbleStateMachine.BubbleContent.EMPTY);
        assertEquals(OrbVisualState.LISTENING_ACTIVE, mutedListeningUi.visualState());

        // ERROR 与 SUSPENDED 高于 PAUSED 与 MUTED
        AgentRealtimeView errorPausedView = new AgentRealtimeView(
                "rt_1", "agent.companion",
                AgentRealtimeMode.AMBIENT_COMPANION,
                AgentUiActivity.ERROR,
                BotVisualState.ERROR,
                false, false, true, "gpt-realtime", null,
                VoiceTurnPolicy.BARGE_IN, true, false, false, true, 0f,
                null, null, List.of(), null, null, 1_000L, null);
        OrbUiState errorPausedUi = OrbUiMapper.map(
                new AgentRealtimeSnapshot(true, true, errorPausedView, 1L),
                false, OrbBubbleStateMachine.BubbleContent.EMPTY);
        assertEquals(OrbVisualState.ERROR, errorPausedUi.visualState());
    }

    @Test
    public void proactiveMicroBubbleMakesOrbVisibleEvenWhenVoiceSessionIsIdle() {
        AgentRealtimeSnapshot idle = new AgentRealtimeSnapshot(true, true, null, 1L);
        OrbBubbleStateMachine fsm = new OrbBubbleStateMachine();
        fsm.pushProactiveBubble("evt-proactive-1", "炉灶还没关火，请确认。", 1_000L);

        OrbBubbleStateMachine.BubbleContent bubble = fsm.update(idle, false, true, 1_500L, HINTS);
        OrbUiState visible = OrbUiMapper.map(idle, false, bubble);
        assertTrue(visible.isVisible());
        assertTrue(visible.assistantBubbleVisible());
        assertEquals("炉灶还没关火，请确认。", visible.assistantBubbleText());

        // 全屏通话页或全局开关关闭时隐藏
        assertEquals(OrbUiState.HIDDEN, OrbUiMapper.map(idle, true, bubble));
        AgentRealtimeSnapshot disabled = new AgentRealtimeSnapshot(false, true, null, 1L);
        assertEquals(OrbUiState.HIDDEN, OrbUiMapper.map(disabled, false, bubble));
    }

    private static AgentRealtimeSnapshot snapshot(
            AgentUiActivity activity, boolean hasVideo, String userText, String assistantText) {
        AgentRealtimeView view = new AgentRealtimeView(
                "rt_1", "agent.companion",
                AgentRealtimeMode.AMBIENT_COMPANION,
                activity,
                BotVisualState.OBSERVING,
                true, true, false, "qwen3.8-omni-flash-realtime", null,
                VoiceTurnPolicy.BARGE_IN, false, hasVideo, false, true, 0.2f,
                userText, assistantText, List.of(), null, null, 1_000L, null);
        return new AgentRealtimeSnapshot(true, true, view, 1L);
    }
}
