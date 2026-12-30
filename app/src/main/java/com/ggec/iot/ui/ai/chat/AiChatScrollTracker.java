package com.ggec.iot.ui.ai.chat;

import androidx.annotation.NonNull;

import java.util.List;

/**
 * 文本对话列表自动贴底状态机（纯 Java，零 Android View 依赖，可完整单元测试）：
 * <ul>
 *   <li>初始处于跟随最底部模式 ({@code followBottom = true})；</li>
 *   <li>仅当用户手动向上拖拽离开底部超过容差时才暂停自动跟随；</li>
 *   <li>滑回底部容差内、点击回底按钮、切换会话、发送/同步新用户消息或重生成时恢复贴底；</li>
 *   <li>流式输出期间最后一条消息文本/图片持续增高时同样触发自动贴底，彻底解决长对话断滚。</li>
 * </ul>
 */
final class AiChatScrollTracker {

    private boolean followBottom = true;
    private boolean userDragging = false;
    private boolean pendingJumpToEnd = true;

    private String firstMessageId = "";
    private int lastCount = 0;
    private String lastTailId = "";
    private int lastTailTextLen = 0;
    private boolean lastTailHasImage = false;
    private boolean lastTailStreaming = false;

    void onJumpToEndRequested() {
        followBottom = true;
        pendingJumpToEnd = true;
    }

    void onUserDragStart() {
        userDragging = true;
    }

    void onUserScrolled(int dy, boolean withinBottomTolerance) {
        if (withinBottomTolerance) {
            followBottom = true;
        } else if (userDragging && dy < 0) {
            followBottom = false;
        }
    }

    void onScrollIdle(boolean withinBottomTolerance) {
        userDragging = false;
        if (withinBottomTolerance) {
            followBottom = true;
        }
    }

    /**
     * 当新消息列表提交给 Adapter 时调用，返回是否应在提交完成后立即贴底滚动。
     */
    boolean onListSubmitted(@NonNull List<AiMessageUi> list) {
        if (list.isEmpty()) {
            firstMessageId = "";
            lastCount = 0;
            lastTailId = "";
            lastTailTextLen = 0;
            lastTailHasImage = false;
            lastTailStreaming = false;
            followBottom = true;
            pendingJumpToEnd = true;
            return false;
        }

        String firstId = list.get(0).id();
        AiMessageUi tail = list.get(list.size() - 1);
        int tailTextLen = tail.text().length();
        boolean tailHasImage = tail.imageBytes() != null && tail.imageBytes().length > 0;
        boolean tailStreaming = tail.streaming();

        boolean conversationChanged = !firstId.equals(firstMessageId) || list.size() < lastCount;
        boolean appended = list.size() > lastCount;
        boolean appendedUserTurn = appended && tail.fromUser();
        boolean tailMutated = !tail.id().equals(lastTailId)
                || tailTextLen != lastTailTextLen
                || tailHasImage != lastTailHasImage
                || tailStreaming != lastTailStreaming;

        firstMessageId = firstId;
        lastCount = list.size();
        lastTailId = tail.id();
        lastTailTextLen = tailTextLen;
        lastTailHasImage = tailHasImage;
        lastTailStreaming = tailStreaming;

        if (conversationChanged || appendedUserTurn) {
            followBottom = true;
        }

        boolean forceJump = pendingJumpToEnd || conversationChanged || appendedUserTurn;
        pendingJumpToEnd = false;
        if (forceJump) {
            return true;
        }
        return followBottom && !userDragging && (appended || tailMutated);
    }

    /** 视口尺寸变化（如软键盘弹出）或异步图片加载撑高条目时，是否应维持贴底。 */
    boolean shouldSnapOnLayoutChange(int itemCount) {
        return itemCount > 0 && followBottom && !userDragging;
    }

    boolean isFollowingBottom() {
        return followBottom;
    }
}
