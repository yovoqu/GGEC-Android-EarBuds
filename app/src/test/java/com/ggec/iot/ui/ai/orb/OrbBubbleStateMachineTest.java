package com.ggec.iot.ui.ai.orb;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.domain.ai.agent.AgentActivityView;
import com.ggec.iot.domain.ai.agent.AgentDualBrainView;
import com.ggec.iot.domain.ai.agent.AgentRealtimeMode;
import com.ggec.iot.domain.ai.agent.AgentRealtimeSnapshot;
import com.ggec.iot.domain.ai.agent.AgentRealtimeView;
import com.ggec.iot.domain.ai.agent.AgentTurnView;
import com.ggec.iot.domain.ai.agent.AgentUiActivity;
import com.ggec.iot.domain.ai.bot.BotVisualState;
import com.ggec.iot.domain.ai.model.AiFailureKind;
import com.ggec.iot.domain.ai.model.AiRole;
import com.ggec.iot.domain.ai.voice.VoiceTurnPolicy;

import org.junit.Test;

import java.util.List;

/**
 * {@link OrbBubbleStateMachine} 纯状态机全场景单测：
 * 验证实时对话空闲无常驻气泡、播报后 6s 过期收敛、100ms 音频心跳零历史复活、
 * 侧滑持久关闭与从全屏通话页返回不弹出已读旧消息。
 */
public final class OrbBubbleStateMachineTest {

    private static final OrbBubbleStateMachine.StatusHints HINTS =
            new OrbBubbleStateMachine.StatusHints("正在接通", "正在聆听", "正在思考", "连接异常");

    @Test
    public void realtimeIdleListeningNeverPinsBubbleOrResurrectsHistory() {
        OrbBubbleStateMachine fsm = new OrbBubbleStateMachine();
        List<AgentTurnView> history = List.of(
                new AgentTurnView("u1", AiRole.USER, true, "帮我查一下电量。", true, null, null),
                new AgentTurnView("a1", AiRole.ASSISTANT, false, "电量显示是零。", true, null, null));

        // 1. 新附着到已有历史的空闲实时对话会话（例如刚从全屏通话页返回）-> 必须 HIDDEN，绝不常驻旧消息或“正在聆听”
        AgentRealtimeSnapshot idleWithHistory = snap(
                AgentRealtimeMode.INTERACTIVE_CALL, AgentUiActivity.LISTENING,
                false, false, null, null, history, null);
        OrbBubbleStateMachine.BubbleContent first = fsm.update(idleWithHistory, false, true, 1_000L, HINTS);
        assertEquals(OrbBubbleStateMachine.Phase.HIDDEN, first.phase());
        assertFalse(first.hasVisibleContent());

        // 2. 连续 100ms 音频电平心跳刷新 -> 始终保持 HIDDEN，绝不翻找 turns 复活“帮我查一下电量。”
        for (int i = 1; i <= 20; i++) {
            OrbBubbleStateMachine.BubbleContent tick =
                    fsm.update(idleWithHistory, false, true, 1_000L + i * 100L, HINTS);
            assertEquals(OrbBubbleStateMachine.Phase.HIDDEN, tick.phase());
            assertFalse(tick.hasVisibleContent());
        }
    }

    @Test
    public void realtimeConversationTurnHoldsReplyForSixSecondsThenExpiresCleanly() {
        OrbBubbleStateMachine fsm = new OrbBubbleStateMachine();
        AgentTurnView u1 = new AgentTurnView("u1", AiRole.USER, true, "帮我查一下电量。", true, null, null);
        AgentTurnView a1 = new AgentTurnView("a1", AiRole.ASSISTANT, false, "当前电量85%。", true, null, null);

        // 1. 空闲待机 -> HIDDEN
        assertEquals(OrbBubbleStateMachine.Phase.HIDDEN, fsm.update(
                snap(AgentRealtimeMode.INTERACTIVE_CALL, AgentUiActivity.LISTENING,
                        false, false, null, null, List.of(), null),
                false, true, 1_000L, HINTS).phase());

        // 2. 用户开口说话（VAD 检测到人声 + 实时转写）-> ACTIVE_TURN 显示用户气泡
        OrbBubbleStateMachine.BubbleContent speakingUser = fsm.update(
                snap(AgentRealtimeMode.INTERACTIVE_CALL, AgentUiActivity.LISTENING,
                        true, false, "帮我查一下电量。", null, List.of(), null),
                false, true, 2_000L, HINTS);
        assertEquals(OrbBubbleStateMachine.Phase.ACTIVE_TURN, speakingUser.phase());
        assertTrue(speakingUser.showUser());
        assertEquals("帮我查一下电量。", speakingUser.userText());
        assertFalse(speakingUser.showAssistant());

        // 3. 思考中 -> 显示用户气泡 + “正在思考”
        OrbBubbleStateMachine.BubbleContent thinking = fsm.update(
                snap(AgentRealtimeMode.INTERACTIVE_CALL, AgentUiActivity.THINKING,
                        false, false, null, null, List.of(u1), null),
                false, true, 3_000L, HINTS);
        assertEquals(OrbBubbleStateMachine.Phase.ACTIVE_TURN, thinking.phase());
        assertEquals("帮我查一下电量。", thinking.userText());
        assertEquals("正在思考", thinking.assistantText());

        // 4. 播报中 -> 显示用户气泡 + 助手回复
        OrbBubbleStateMachine.BubbleContent speaking = fsm.update(
                snap(AgentRealtimeMode.INTERACTIVE_CALL, AgentUiActivity.SPEAKING,
                        false, false, null, "当前电量85%。", List.of(u1), null),
                false, true, 4_000L, HINTS);
        assertEquals(OrbBubbleStateMachine.Phase.ACTIVE_TURN, speaking.phase());
        assertEquals("帮我查一下电量。", speaking.userText());
        assertEquals("当前电量85%。", speaking.assistantText());

        // 5. 播报结束回到实时对话空闲 LISTENING -> 进入 HOLDING_REPLY 并保持 6000ms
        AgentRealtimeSnapshot settledIdle = snap(
                AgentRealtimeMode.INTERACTIVE_CALL, AgentUiActivity.LISTENING,
                false, false, null, null, List.of(u1, a1), null);
        OrbBubbleStateMachine.BubbleContent held = fsm.update(settledIdle, false, true, 5_000L, HINTS);
        assertEquals(OrbBubbleStateMachine.Phase.HOLDING_REPLY, held.phase());
        assertEquals("帮我查一下电量。", held.userText());
        assertEquals("当前电量85%。", held.assistantText());
        assertEquals(11_000L, held.expiresAtMs());
        assertEquals(6_000L, held.remainingDelayMs(5_000L));

        // 5.9 秒仍在阅读窗内
        OrbBubbleStateMachine.BubbleContent stillHeld = fsm.update(settledIdle, false, true, 10_900L, HINTS);
        assertEquals(OrbBubbleStateMachine.Phase.HOLDING_REPLY, stillHeld.phase());
        assertTrue(stillHeld.hasVisibleContent());

        // 6. 满 6 秒到期 -> 彻底收敛为 HIDDEN，后续心跳永不复活
        OrbBubbleStateMachine.BubbleContent expired = fsm.update(settledIdle, false, true, 11_000L, HINTS);
        assertEquals(OrbBubbleStateMachine.Phase.HIDDEN, expired.phase());
        assertFalse(expired.hasVisibleContent());
        assertEquals(0L, expired.remainingDelayMs(11_000L));

        OrbBubbleStateMachine.BubbleContent muchLater = fsm.update(settledIdle, false, true, 2_000_000L, HINTS);
        assertEquals(OrbBubbleStateMachine.Phase.HIDDEN, muchLater.phase());
        assertFalse(muchLater.hasVisibleContent());
    }

    @Test
    public void swipeDismissPersistsAcrossTicksUntilNewTurnAndFullscreenMarksHistorySeen() {
        OrbBubbleStateMachine fsm = new OrbBubbleStateMachine();
        AgentTurnView u1 = new AgentTurnView("u1", AiRole.USER, true, "第一句", true, null, null);
        AgentTurnView a1 = new AgentTurnView("a1", AiRole.ASSISTANT, false, "第一句回复", true, null, null);

        AgentRealtimeSnapshot speaking = snap(
                AgentRealtimeMode.INTERACTIVE_CALL, AgentUiActivity.SPEAKING,
                false, false, "第一句", "第一句回复", List.of(u1), null);
        assertTrue(fsm.update(speaking, false, true, 1_000L, HINTS).hasVisibleContent());

        // 用户在播报中侧滑关闭 -> 立即隐藏，且播报结束后不进入 HOLDING_REPLY
        fsm.onUserDismiss(speaking);
        assertFalse(fsm.update(speaking, false, true, 1_200L, HINTS).hasVisibleContent());
        AgentRealtimeSnapshot idle1 = snap(
                AgentRealtimeMode.INTERACTIVE_CALL, AgentUiActivity.LISTENING,
                false, false, null, null, List.of(u1, a1), null);
        assertEquals(OrbBubbleStateMachine.Phase.HIDDEN,
                fsm.update(idle1, false, true, 2_000L, HINTS).phase());

        // 全屏通话页前台发生第二轮对话（u2/a2），返回上一级后绝不弹出已读旧消息
        AgentTurnView u2 = new AgentTurnView("u2", AiRole.USER, true, "全屏页提问", true, null, null);
        AgentTurnView a2 = new AgentTurnView("a2", AiRole.ASSISTANT, false, "全屏页回复", true, null, null);
        AgentRealtimeSnapshot idle2 = snap(
                AgentRealtimeMode.INTERACTIVE_CALL, AgentUiActivity.LISTENING,
                false, false, null, null, List.of(u1, a1, u2, a2), null);
        assertEquals(OrbBubbleStateMachine.Phase.HIDDEN,
                fsm.update(idle2, true, true, 3_000L, HINTS).phase());
        assertEquals(OrbBubbleStateMachine.Phase.HIDDEN,
                fsm.update(idle2, false, true, 3_100L, HINTS).phase());

        // 真正开始第三轮新提问（u3）-> 正常重新唤起气泡，且不复活 u2
        OrbBubbleStateMachine.BubbleContent noiseOnly = fsm.update(
                snap(AgentRealtimeMode.INTERACTIVE_CALL, AgentUiActivity.LISTENING,
                        true, false, null, null, List.of(u1, a1, u2, a2), null),
                false, true, 4_000L, HINTS);
        assertEquals(OrbBubbleStateMachine.Phase.ACTIVE_TURN, noiseOnly.phase());
        assertNull("噪声触发 VAD 时绝不能复活旧用户文本 u2", noiseOnly.userText());
        assertEquals("正在聆听", noiseOnly.assistantText());

        // 噪声结束且无回复 -> 立刻回归 HIDDEN
        assertEquals(OrbBubbleStateMachine.Phase.HIDDEN,
                fsm.update(idle2, false, true, 4_500L, HINTS).phase());
    }

    @Test
    public void errorAndSlowBrainTaskAreDismissibleAndUserBubbleSettingIsRespected() {
        OrbBubbleStateMachine fsm = new OrbBubbleStateMachine();

        AgentRealtimeSnapshot speaking = snap(
                AgentRealtimeMode.AMBIENT_COMPANION, AgentUiActivity.SPEAKING,
                false, false, "今天天气", "晴朗 22 度", List.of(), null);
        OrbBubbleStateMachine.BubbleContent hideUser = fsm.update(speaking, false, false, 1_000L, HINTS);
        assertFalse(hideUser.showUser());
        assertNull(hideUser.userText());
        assertTrue(hideUser.showAssistant());
        assertEquals("晴朗 22 度", hideUser.assistantText());

        AgentRealtimeSnapshot errorSnap = snap(
                AgentRealtimeMode.INTERACTIVE_CALL, AgentUiActivity.ERROR,
                false, false, null, null, List.of(), AiFailureKind.NETWORK);
        OrbBubbleStateMachine.BubbleContent err = fsm.update(errorSnap, false, true, 2_000L, HINTS);
        assertEquals(OrbBubbleStateMachine.Phase.TRANSIENT_STATUS, err.phase());
        assertEquals("连接异常", err.assistantText());

        fsm.onUserDismiss(errorSnap);
        assertEquals(OrbBubbleStateMachine.Phase.HIDDEN,
                fsm.update(errorSnap, false, true, 2_100L, HINTS).phase());
    }

    @Test
    public void proactiveMicroBubbleDisplaysForEightSecondsWhenIdleAndSupportsDismissAndExpiry() {
        OrbBubbleStateMachine fsm = new OrbBubbleStateMachine();
        AgentRealtimeSnapshot idleNoSession = new AgentRealtimeSnapshot(
                true, true, AgentUiActivity.IDLE, null, AgentDualBrainView.EMPTY, 1L);

        fsm.pushProactiveBubble("evt-1", "前方台阶较高，注意脚下安全。", 1_000L);
        OrbBubbleStateMachine.BubbleContent active =
                fsm.update(idleNoSession, false, true, 1_000L, HINTS);
        assertEquals(OrbBubbleStateMachine.Phase.PROACTIVE_MICRO_BUBBLE, active.phase());
        assertTrue(active.showAssistant());
        assertFalse(active.showUser());
        assertEquals("前方台阶较高，注意脚下安全。", active.assistantText());
        assertEquals(1_000L + OrbBubbleStateMachine.PROACTIVE_BUBBLE_TTL_MS, active.expiresAtMs());
        assertEquals(OrbBubbleStateMachine.PROACTIVE_BUBBLE_TTL_MS, active.remainingDelayMs(1_000L));

        // 7.99s 仍保持可见
        OrbBubbleStateMachine.BubbleContent stillActive =
                fsm.update(idleNoSession, false, true, 8_999L, HINTS);
        assertEquals(OrbBubbleStateMachine.Phase.PROACTIVE_MICRO_BUBBLE, stillActive.phase());
        assertTrue(stillActive.hasVisibleContent());

        // 满 8s 自动收敛为 HIDDEN
        OrbBubbleStateMachine.BubbleContent expired =
                fsm.update(idleNoSession, false, true, 9_000L, HINTS);
        assertEquals(OrbBubbleStateMachine.Phase.HIDDEN, expired.phase());
        assertFalse(expired.hasVisibleContent());

        // 侧滑立即关闭主动微气泡
        fsm.pushProactiveBubble("evt-2", "门还没关严。", 10_000L);
        assertEquals(OrbBubbleStateMachine.Phase.PROACTIVE_MICRO_BUBBLE,
                fsm.update(idleNoSession, false, true, 10_500L, HINTS).phase());
        fsm.onUserDismiss(idleNoSession);
        assertEquals(OrbBubbleStateMachine.Phase.HIDDEN,
                fsm.update(idleNoSession, false, true, 10_600L, HINTS).phase());

        // 在静默聆听中推送主动微气泡，进入全屏页时清空
        AgentRealtimeSnapshot silent = snap(
                AgentRealtimeMode.AMBIENT_COMPANION, AgentUiActivity.SILENT_LISTENING,
                false, false, null, null, List.of(), null);
        fsm.pushProactiveBubble("evt-3", "咖啡杯快满了。", 20_000L);
        OrbBubbleStateMachine.BubbleContent duringSilent =
                fsm.update(silent, false, true, 20_100L, HINTS);
        assertEquals(OrbBubbleStateMachine.Phase.PROACTIVE_MICRO_BUBBLE, duringSilent.phase());
        assertEquals("咖啡杯快满了。", duringSilent.assistantText());

        assertEquals(OrbBubbleStateMachine.Phase.HIDDEN,
                fsm.update(silent, true, true, 20_200L, HINTS).phase());
        assertEquals(OrbBubbleStateMachine.Phase.HIDDEN,
                fsm.update(silent, false, true, 20_300L, HINTS).phase());
    }

    private static AgentRealtimeSnapshot snap(
            AgentRealtimeMode mode,
            AgentUiActivity activity,
            boolean userSpeaking,
            boolean explicitHold,
            String liveUser,
            String liveAssistant,
            List<AgentTurnView> turns,
            AiFailureKind errorKind) {
        AgentRealtimeView view = new AgentRealtimeView(
                "rt_1", "agent.companion",
                mode,
                activity,
                BotVisualState.LISTENING,
                errorKind == null,
                errorKind == null,
                false,
                "qwen3.8-omni-flash-realtime",
                null,
                VoiceTurnPolicy.BARGE_IN,
                false,
                false,
                explicitHold,
                mode == AgentRealtimeMode.AMBIENT_COMPANION,
                0.2f,
                liveUser,
                liveAssistant,
                turns,
                errorKind,
                null,
                1_000L,
                null,
                AgentActivityView.IDLE,
                userSpeaking);
        return new AgentRealtimeSnapshot(true, true, AgentUiActivity.IDLE, view, AgentDualBrainView.EMPTY, 1L);
    }
}
