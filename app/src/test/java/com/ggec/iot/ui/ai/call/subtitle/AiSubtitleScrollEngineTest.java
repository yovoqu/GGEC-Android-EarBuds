package com.ggec.iot.ui.ai.call.subtitle;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

public class AiSubtitleScrollEngineTest {

    private FakeScrollTarget target;
    private FakePillListener pillListener;
    private AiSubtitleScrollEngine engine;

    private static final int TOLERANCE_PX = 50;

    @Before
    public void setUp() {
        target = new FakeScrollTarget();
        pillListener = new FakePillListener();
        engine = new AiSubtitleScrollEngine(target, pillListener, TOLERANCE_PX);
    }

    @Test
    public void onContentUpdatedWhenAtBottomTriggersImmediateScroll() {
        target.contentHeight = 500;
        target.viewportScrollY = 200;
        target.viewportHeight = 300; // 500 - (200 + 300) = 0 <= 50

        engine.onContentUpdated(true);

        assertEquals(1, target.immediateScrollCount);
        assertFalse(engine.isScrolledUp());
        assertFalse(pillListener.lastPillVisible);
    }

    @Test
    public void onUserTouchDownLocksAutomaticScroll() {
        target.contentHeight = 500;
        target.viewportScrollY = 200;
        target.viewportHeight = 300;

        engine.onTouchDownOrMove();
        assertTrue(engine.isUserTouching());

        // 用户按住屏幕时，新流式文本到达严禁触发滚动
        engine.onContentUpdated(true);
        assertEquals(0, target.immediateScrollCount);

        engine.onTouchUpOrCancel();
        assertFalse(engine.isUserTouching());
    }

    @Test
    public void evaluateScrollPositionDetectsScrolledUpAndShowsPill() {
        target.contentHeight = 1000;
        target.viewportScrollY = 200;
        target.viewportHeight = 300; // 1000 - 500 = 500 > 50 (上滑查看历史)

        // 先上滑判定
        engine.evaluateScrollPosition();

        assertTrue(engine.isScrolledUp());
        // 首次还没有内容更新，设置有内容
        engine.onContentUpdated(true);
        assertTrue(pillListener.lastPillVisible);

        // 新流式内容到达时，保持阅读锁定，绝不弹回
        engine.onContentUpdated(true);
        assertEquals(0, target.immediateScrollCount);
        assertTrue(pillListener.lastPillVisible);
    }

    @Test
    public void scrollToLatestClickedSmoothlyReturnsToBottomAndHidesPill() {
        target.contentHeight = 1000;
        target.viewportScrollY = 200;
        target.viewportHeight = 300;
        engine.onContentUpdated(true);
        engine.evaluateScrollPosition();
        assertTrue(engine.isScrolledUp());

        // 点击胶囊
        engine.onScrollToLatestClicked();

        assertFalse(engine.isScrolledUp());
        assertFalse(pillListener.lastPillVisible);
        assertEquals(1, target.smoothScrollCount);
    }

    @Test
    public void longConversationContentGrowthWithoutUserGestureNeverLocksAutoScroll() {
        target.contentHeight = 800;
        target.viewportScrollY = 500;
        target.viewportHeight = 300; // 贴底

        engine.onContentUpdated(true);
        long firstToken = engine.programmaticToken();
        assertEquals(1, target.immediateScrollCount);

        // 模拟长对话新增一条高消息或图片异步展开，layout 完成后内容暴增至 1200，scrollY 尚停在 500
        engine.onProgrammaticScrollFinished(firstToken);
        target.contentHeight = 1200;
        engine.onScrollChanged(500);

        // 因为用户从未触摸上滑，绝不能误锁为历史阅读态
        assertFalse(engine.isScrolledUp());
        assertFalse(pillListener.lastPillVisible);

        // 布局高度变化钩子触发自动贴底
        engine.onLayoutHeightChanged();
        assertEquals(2, target.immediateScrollCount);
    }

    @Test
    public void staleProgrammaticScrollCompletionDoesNotClearNewerToken() {
        target.contentHeight = 900;
        target.viewportScrollY = 600;
        target.viewportHeight = 300;

        engine.onContentUpdated(true);
        long t1 = engine.programmaticToken();
        engine.onContentUpdated(true);
        long t2 = engine.programmaticToken();

        engine.onProgrammaticScrollFinished(t1);
        assertTrue(engine.isProgrammaticScrolling());

        engine.onProgrammaticScrollFinished(t2);
        assertFalse(engine.isProgrammaticScrolling());
    }

    @Test
    public void newUserTurnForcesScrollBackToBottomEvenIfPreviouslyScrolledUp() {
        target.contentHeight = 1500;
        target.viewportScrollY = 200;
        target.viewportHeight = 300;
        engine.onTouchDownOrMove();
        engine.onScrollChanged(200);
        engine.onTouchUpOrCancel();
        assertTrue(engine.isScrolledUp());

        engine.onContentUpdated(true, true);

        assertFalse(engine.isScrolledUp());
        assertFalse(pillListener.lastPillVisible);
        assertEquals(1, target.immediateScrollCount);
    }

    private static final class FakeScrollTarget implements AiSubtitleScrollEngine.ScrollTarget {
        int contentHeight = 0;
        int viewportScrollY = 0;
        int viewportHeight = 0;
        int immediateScrollCount = 0;
        int smoothScrollCount = 0;

        @Override
        public int getContentHeight() {
            return contentHeight;
        }

        @Override
        public int getViewportScrollY() {
            return viewportScrollY;
        }

        @Override
        public int getViewportHeight() {
            return viewportHeight;
        }

        @Override
        public void scrollToBottomImmediate() {
            immediateScrollCount++;
        }

        @Override
        public void smoothScrollToBottom() {
            smoothScrollCount++;
        }
    }

    private static final class FakePillListener implements AiSubtitleScrollEngine.PillListener {
        boolean lastPillVisible = false;

        @Override
        public void onPillVisibilityChanged(boolean visible) {
            this.lastPillVisible = visible;
        }
    }
}
