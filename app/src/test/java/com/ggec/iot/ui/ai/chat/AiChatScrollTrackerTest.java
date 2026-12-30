package com.ggec.iot.ui.ai.chat;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.domain.ai.model.AiRole;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

public final class AiChatScrollTrackerTest {

    @Test
    public void longConversationFollowsStreamingGrowthAndNewTurns() {
        AiChatScrollTracker tracker = new AiChatScrollTracker();
        List<AiMessageUi> initial = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            initial.add(msg("u_" + i, AiRole.USER, "问题 " + i, false, null));
            initial.add(msg("a_" + i, AiRole.ASSISTANT, "回答 " + i, false, null));
        }
        assertTrue(tracker.onListSubmitted(initial));

        // 末尾追加一条流式助手回复并不断增高（list.size 不变，但文本持续增长）
        List<AiMessageUi> streaming1 = new ArrayList<>(initial);
        streaming1.add(msg("a_stream", AiRole.ASSISTANT, "正在生成第一行", true, null));
        assertTrue(tracker.onListSubmitted(streaming1));

        List<AiMessageUi> streaming2 = new ArrayList<>(initial);
        streaming2.add(msg("a_stream", AiRole.ASSISTANT, "正在生成第一行\n第二行\n第三行", true, null));
        assertTrue(tracker.onListSubmitted(streaming2));

        // 图片附件到达或布局高度变化也继续贴底
        assertTrue(tracker.shouldSnapOnLayoutChange(streaming2.size()));
    }

    @Test
    public void userDragUpPausesFollowUntilReturningNearBottomOrNewUserTurn() {
        AiChatScrollTracker tracker = new AiChatScrollTracker();
        List<AiMessageUi> list = new ArrayList<>();
        list.add(msg("u_1", AiRole.USER, "你好", false, null));
        list.add(msg("a_1", AiRole.ASSISTANT, "第一段", true, null));
        assertTrue(tracker.onListSubmitted(list));

        // 用户手动向上拖动离开底部
        tracker.onUserDragStart();
        tracker.onUserScrolled(-120, false);
        tracker.onScrollIdle(false);
        assertFalse(tracker.isFollowingBottom());
        assertFalse(tracker.shouldSnapOnLayoutChange(list.size()));

        // 流式继续输出时不打扰用户阅读历史
        List<AiMessageUi> streamingMore = List.of(
                msg("u_1", AiRole.USER, "你好", false, null),
                msg("a_1", AiRole.ASSISTANT, "第一段\n第二段", true, null));
        assertFalse(tracker.onListSubmitted(streamingMore));

        // 用户发送新消息（含图片即时消息）时强制回到底部
        List<AiMessageUi> withNewUser = List.of(
                msg("u_1", AiRole.USER, "你好", false, null),
                msg("a_1", AiRole.ASSISTANT, "第一段\n第二段", false, null),
                msg("u_2", AiRole.USER, "", false, new byte[]{1, 2, 3}));
        assertTrue(tracker.onListSubmitted(withNewUser));
        assertTrue(tracker.isFollowingBottom());
    }

    @Test
    public void scrollingBackWithinBottomToleranceResumesFollow() {
        AiChatScrollTracker tracker = new AiChatScrollTracker();
        List<AiMessageUi> list = List.of(
                msg("u_1", AiRole.USER, "问题", false, null),
                msg("a_1", AiRole.ASSISTANT, "回答", false, null));
        assertTrue(tracker.onListSubmitted(list));

        tracker.onUserDragStart();
        tracker.onUserScrolled(-80, false);
        tracker.onScrollIdle(false);
        assertFalse(tracker.isFollowingBottom());

        tracker.onUserDragStart();
        tracker.onUserScrolled(80, true);
        tracker.onScrollIdle(true);
        assertTrue(tracker.isFollowingBottom());
    }

    private static AiMessageUi msg(
            String id,
            AiRole role,
            String text,
            boolean streaming,
            byte[] imageBytes) {
        return new AiMessageUi(
                id,
                role,
                role == AiRole.USER,
                text,
                null,
                false,
                streaming,
                AiMessageUi.Notice.NONE,
                null,
                role == AiRole.TOOL ? "工具调用结果" : "GPT",
                0L,
                0,
                false,
                false,
                true,
                imageBytes,
                imageBytes != null ? "image/jpeg" : null);
    }
}
