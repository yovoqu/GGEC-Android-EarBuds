package com.ggec.iot.ui.ai.chat;

import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.ggec.iot.R;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.common.YoComponents;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.HeightRevealAnimator;
import com.ggec.iot.ui.design.motion.ScrollEdgeController;
import com.yohu.youi.api.controls.YoButton;

import java.util.List;

/**
 * 对话内容区：消息列表、空态、存储失败条和回到底部按钮。
 * 只负责展示与滚动表现，不调用会话、不读设置。
 */
final class AiChatContentView extends FrameLayout {

    interface Listener {
        void onSuggestion(@NonNull String text);
        void onScrollEdgeFraction(float fraction);
        void onOpenSettings();
    }

    private static final float BOTTOM_TOLERANCE_DP = 24f;

    private final Listener listener;
    private final LinearLayoutManager layoutManager;
    private final RecyclerView messages;
    private final AiMessageAdapter adapter;
    private final AiEmptyStateView emptyState;
    private final TextView storageBanner;
    private final YoButton toBottom;
    private final AiChatScrollTracker scrollTracker = new AiChatScrollTracker();
    private final int bottomTolerancePx;
    private final Runnable snapBottomRunnable = this::alignLastItemBottom;

    AiChatContentView(@NonNull AppCompatActivity activity, @NonNull AiTheme theme,
                      @NonNull YoComponents components, @NonNull AiMessageActions actions,
                      @NonNull Listener listener) {
        super(activity);
        this.listener = listener;
        this.bottomTolerancePx = theme.dp(BOTTOM_TOLERANCE_DP);

        messages = new RecyclerView(activity);
        layoutManager = new LinearLayoutManager(activity);
        layoutManager.setStackFromEnd(true);
        messages.setLayoutManager(layoutManager);
        adapter = new AiMessageAdapter(theme, actions, this::onItemHeightExpanded);
        messages.setAdapter(adapter);
        messages.setClipToPadding(false);
        messages.setPadding(0, theme.dp(10), 0, theme.dp(AiTheme.SPACE_S));
        messages.setOverScrollMode(View.OVER_SCROLL_NEVER);
        messages.setItemAnimator(null);
        ScrollEdgeController.attach(messages, listener::onScrollEdgeFraction);
        messages.addOnScrollListener(new RecyclerView.OnScrollListener() {
            @Override
            public void onScrollStateChanged(@NonNull RecyclerView recyclerView, int newState) {
                if (newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                    scrollTracker.onUserDragStart();
                } else if (newState == RecyclerView.SCROLL_STATE_IDLE) {
                    scrollTracker.onScrollIdle(isWithinBottomTolerance());
                    updateToBottom();
                }
            }

            @Override
            public void onScrolled(@NonNull RecyclerView recyclerView, int dx, int dy) {
                scrollTracker.onUserScrolled(dy, isWithinBottomTolerance());
                updateToBottom();
            }
        });
        messages.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if ((bottom - top) != (oldBottom - oldTop)
                    && scrollTracker.shouldSnapOnLayoutChange(adapter.getItemCount())) {
                scheduleSnapToAbsoluteBottom();
            }
        });
        addView(messages, matchParent());

        emptyState = new AiEmptyStateView(theme, new AiEmptyStateView.Listener() {
            @Override
            public void onSuggestion(@NonNull String text) {
                scrollTracker.onJumpToEndRequested();
                listener.onSuggestion(text);
            }

            @Override
            public void onOpenSettings() {
                listener.onOpenSettings();
            }
        });
        addView(emptyState, matchParent());

        storageBanner = theme.text(AiTheme.TEXT_CAPTION_LARGE, theme.warning, AiTheme.Weight.MEDIUM);
        storageBanner.setText(R.string.ai_storage_failed);
        storageBanner.setGravity(Gravity.CENTER);
        storageBanner.setBackgroundColor(theme.warningSoft);
        storageBanner.setPadding(theme.dp(AiTheme.SPACE_L), theme.dp(AiTheme.SPACE_S),
                theme.dp(AiTheme.SPACE_L), theme.dp(AiTheme.SPACE_S));
        storageBanner.setVisibility(View.GONE);
        addView(storageBanner, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP));

        toBottom = YoButton.create(activity)
                .setIcon(R.drawable.ic_ai_arrow_down)
                .setShape(YoButton.Shape.CIRCULAR)
                .setSize(YoButton.Size.SMALL)
                .build();
        toBottom.getView().setContentDescription(activity.getString(R.string.ai_scroll_to_bottom));
        toBottom.getView().setVisibility(View.GONE);
        LayoutParams toBottomParams = new LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        toBottomParams.bottomMargin = theme.dp(AiTheme.SPACE_S);
        addView(toBottom.getView(), toBottomParams);
        toBottom.setOnClickListener(view -> scrollToEnd());
        AppMotion.attachPressFeedback(toBottom.getView(), AppTokens.PRESS_SCALE_BUTTON);
        components.own(toBottom::destroy);
    }

    void render(@NonNull AiChatUiState state) {
        List<AiMessageUi> list = state.messages();
        boolean showEmpty = state.welcome() != AiChatUiState.Welcome.NONE;
        boolean animate = isAttachedToWindow() && isLaidOut();
        emptyState.setMode(state.welcome(), state.voiceReady());
        if (showEmpty) {
            AppMotion.crossfadeSwitch(emptyState, messages, animate);
            listener.onScrollEdgeFraction(0f);
        } else {
            AppMotion.crossfadeSwitch(messages, emptyState, animate);
        }
        HeightRevealAnimator.setExpanded(storageBanner, state.storageFailed(), animate);

        boolean shouldFollow = scrollTracker.onListSubmitted(list);
        adapter.submitList(list, () -> {
            if (shouldFollow && !list.isEmpty()) {
                snapToAbsoluteBottom();
            } else {
                updateToBottom();
            }
        });
    }

    void jumpToEnd() {
        scrollTracker.onJumpToEndRequested();
    }

    void scrollToEnd() {
        scrollTracker.onJumpToEndRequested();
        snapToAbsoluteBottom();
    }

    private void onItemHeightExpanded() {
        if (scrollTracker.shouldSnapOnLayoutChange(adapter.getItemCount())) {
            scheduleSnapToAbsoluteBottom();
        }
    }

    private void snapToAbsoluteBottom() {
        int count = adapter.getItemCount();
        if (count <= 0) {
            return;
        }
        int last = count - 1;
        View lastView = layoutManager.findViewByPosition(last);
        if (lastView == null) {
            messages.scrollToPosition(last);
        }
        scheduleSnapToAbsoluteBottom();
    }

    private void scheduleSnapToAbsoluteBottom() {
        messages.removeCallbacks(snapBottomRunnable);
        messages.post(snapBottomRunnable);
    }

    private void alignLastItemBottom() {
        int count = adapter.getItemCount();
        if (count <= 0) {
            updateToBottom();
            return;
        }
        int last = count - 1;
        View lastView = layoutManager.findViewByPosition(last);
        if (lastView == null) {
            messages.scrollToPosition(last);
            messages.post(() -> {
                View settled = layoutManager.findViewByPosition(last);
                if (settled != null) {
                    scrollItemBottomIntoView(settled);
                }
                updateToBottom();
            });
            return;
        }
        scrollItemBottomIntoView(lastView);
        updateToBottom();
    }

    private void scrollItemBottomIntoView(@NonNull View lastView) {
        int viewportBottom = messages.getHeight() - messages.getPaddingBottom();
        int overflow = lastView.getBottom() - viewportBottom;
        if (overflow > 0) {
            messages.scrollBy(0, overflow);
        } else if (messages.canScrollVertically(1)) {
            int remaining = Math.max(0, messages.computeVerticalScrollRange()
                    - messages.computeVerticalScrollOffset()
                    - messages.computeVerticalScrollExtent());
            if (remaining > 0) {
                messages.scrollBy(0, remaining);
            }
        }
    }

    private boolean isWithinBottomTolerance() {
        if (adapter.getItemCount() <= 0 || !messages.canScrollVertically(1)) {
            return true;
        }
        int remaining = messages.computeVerticalScrollRange()
                - messages.computeVerticalScrollOffset()
                - messages.computeVerticalScrollExtent();
        return remaining <= bottomTolerancePx;
    }

    private void updateToBottom() {
        boolean show = !isWithinBottomTolerance() && adapter.getItemCount() > 0;
        AppMotion.setVisibilityScaleFade(toBottom.getView(), show,
                isAttachedToWindow() && isLaidOut());
    }

    @NonNull
    private static LayoutParams matchParent() {
        return new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
    }
}
