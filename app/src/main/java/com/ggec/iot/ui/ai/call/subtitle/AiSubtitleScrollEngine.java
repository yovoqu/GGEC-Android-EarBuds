package com.ggec.iot.ui.ai.call.subtitle;

import androidx.annotation.NonNull;

/**
 * 字幕防弹回智能滚动引擎 (Smart Scroll Controller & State Machine)。
 *
 * <p>高内聚封装：
 * <ul>
 *   <li>严格区分「用户主动上滑手势」与「内容增高导致的临时视口落差」：绝不因新消息或图片展开把
 *       自动跟随态误锁为历史阅读态；</li>
 *   <li>引入程序化滚动代际令牌 ({@code programmaticToken})，杜绝高频流式刷新下的过早解保护竞态；</li>
 *   <li>支持布局高度变化联动 ({@link #onLayoutHeightChanged()}) 与新用户回合自动归位；</li>
 *   <li>与具体 Android View 视图彻底解耦，依赖轻量接口 {@link ScrollTarget} 与 {@link PillListener}。</li>
 * </ul>
 * </p>
 */
public final class AiSubtitleScrollEngine {

    public interface ScrollTarget {
        int getContentHeight();
        int getViewportScrollY();
        int getViewportHeight();
        void scrollToBottomImmediate();
        void smoothScrollToBottom();
    }

    public interface PillListener {
        void onPillVisibilityChanged(boolean visible);
    }

    private final ScrollTarget target;
    private final PillListener pillListener;
    private final int bottomTolerancePx;

    private boolean userIsScrolledUp = false;
    private boolean isUserTouching = false;
    private boolean userScrollGestureActive = false;
    private boolean isProgrammaticScrolling = false;
    private long programmaticToken = 0L;
    private boolean hasContent = false;

    public AiSubtitleScrollEngine(
            @NonNull ScrollTarget target,
            @NonNull PillListener pillListener,
            int bottomTolerancePx
    ) {
        this.target = target;
        this.pillListener = pillListener;
        this.bottomTolerancePx = bottomTolerancePx;
    }

    public void onTouchDownOrMove() {
        isUserTouching = true;
        userScrollGestureActive = true;
        isProgrammaticScrolling = false;
    }

    public void onTouchUpOrCancel() {
        isUserTouching = false;
        evaluateScrollPosition();
        if (!userIsScrolledUp) {
            userScrollGestureActive = false;
        }
    }

    public void onScrollChanged(int scrollY) {
        if (isProgrammaticScrolling) {
            return;
        }
        if (isWithinBottomTolerance()) {
            userIsScrolledUp = false;
            userScrollGestureActive = false;
            updatePillState();
            return;
        }
        // 仅在真实的用户触摸/惯性手势上滑离开底部时才锁定历史阅读态，
        // 绝不因新消息或图片展开撑高内容而误锁自动贴底。
        if (isUserTouching || userScrollGestureActive) {
            userIsScrolledUp = true;
            updatePillState();
        }
    }

    public void onContentUpdated(boolean hasItems) {
        onContentUpdated(hasItems, false);
    }

    public void onContentUpdated(boolean hasItems, boolean forceFollowNewTurn) {
        this.hasContent = hasItems;
        if (!hasItems) {
            userIsScrolledUp = false;
            userScrollGestureActive = false;
            isProgrammaticScrolling = false;
            updatePillState();
            return;
        }

        if (forceFollowNewTurn) {
            userIsScrolledUp = false;
            userScrollGestureActive = false;
        }

        if (userIsScrolledUp || isUserTouching) {
            updatePillState();
            return;
        }

        updatePillState();
        beginProgrammaticImmediateScroll();
    }

    /** 内容容器或视口完成一次布局高度变化（如长对话新增回合、流式换行、异步图片解码展开）时调用。 */
    public void onLayoutHeightChanged() {
        if (!hasContent || userIsScrolledUp || isUserTouching) {
            return;
        }
        if (!isWithinBottomTolerance()) {
            beginProgrammaticImmediateScroll();
        }
    }

    public long programmaticToken() {
        return programmaticToken;
    }

    public void onProgrammaticScrollFinished() {
        isProgrammaticScrolling = false;
    }

    public void onProgrammaticScrollFinished(long token) {
        if (token == programmaticToken) {
            isProgrammaticScrolling = false;
        }
    }

    public void onScrollToLatestClicked() {
        userIsScrolledUp = false;
        userScrollGestureActive = false;
        isUserTouching = false;
        updatePillState();
        programmaticToken++;
        isProgrammaticScrolling = true;
        target.smoothScrollToBottom();
    }

    public void evaluateScrollPosition() {
        if (isWithinBottomTolerance()) {
            userIsScrolledUp = false;
            userScrollGestureActive = false;
        } else {
            userIsScrolledUp = true;
        }
        updatePillState();
    }

    private void beginProgrammaticImmediateScroll() {
        programmaticToken++;
        isProgrammaticScrolling = true;
        target.scrollToBottomImmediate();
    }

    private boolean isWithinBottomTolerance() {
        int contentBottom = target.getContentHeight();
        int viewportBottom = target.getViewportScrollY() + target.getViewportHeight();
        return contentBottom - viewportBottom <= bottomTolerancePx;
    }

    private void updatePillState() {
        boolean shouldShow = userIsScrolledUp && hasContent;
        pillListener.onPillVisibilityChanged(shouldShow);
    }

    public boolean isScrolledUp() {
        return userIsScrolledUp;
    }

    public boolean isUserTouching() {
        return isUserTouching;
    }

    public boolean isProgrammaticScrolling() {
        return isProgrammaticScrolling;
    }
}
