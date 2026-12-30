package com.ggec.iot.ui.ai.orb;

import android.app.Activity;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.widget.FrameLayout;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import com.ggec.iot.R;
import com.ggec.iot.ui.ai.AiTheme;

/**
 * 应用内全局 GGEC Bot AI 悬浮球宿主容器：
 * <ul>
 *   <li>任意方向拖拽 + 240ms 磁吸左/右边缘停靠，跨 Activity 持久化 {@link DockPosition}；</li>
 *   <li>自动翻转气泡与长按快捷药丸弹出方向；</li>
 *   <li>单击悬浮球/气泡进入共享活会话通话页（零断连热切）；</li>
 *   <li>长按 420ms 呼出快捷药丸 [静音 / 打断 / 结束]；</li>
 *   <li>侧滑气泡立即收起。</li>
 * </ul>
 */
public final class AiOrbOverlayHost {

    private static final String TAG_HOST = "ai_orb_host";
    private static final float EDGE_MARGIN_DP = 10f;
    private static final float BUBBLE_GAP_DP = 6f;
    private static final long LONG_PRESS_MS = 420L;

    public interface Actions {
        void onTapOrb();

        void onTogglePause();

        void onToggleMute();

        void onInterrupt();

        void onStopSession();

        void onSwipeDismissBubble();
    }

    /** 跨页面记住悬浮球停靠侧与垂直比例。 */
    public static final class DockPosition {
        boolean dockedRight = true;
        float yFraction = 0.22f;
    }

    private final Activity activity;
    private final AiTheme theme;
    private final DockPosition dock;
    private final Actions actions;
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final LinearLayout container;
    private final AiAvatarOrbView orbView;
    private final AiOrbBubbleView bubbleView;
    private final AiOrbQuickPillView quickPillView;
    private boolean attached;
    private boolean layoutRightOrder = true;
    private boolean currentMuted;
    private boolean currentPaused;
    @Nullable
    private OrbUiState lastUiState;

    public AiOrbOverlayHost(
            @NonNull Activity activity,
            @NonNull DockPosition dock,
            @NonNull Actions actions) {
        this.activity = activity;
        this.theme = AiTheme.of(activity);
        this.dock = dock;
        this.actions = actions;

        container = new LinearLayout(activity);
        container.setTag(TAG_HOST);
        container.setOrientation(LinearLayout.HORIZONTAL);
        container.setGravity(Gravity.CENTER_VERTICAL);
        container.setClipChildren(false);
        container.setClipToPadding(false);

        bubbleView = new AiOrbBubbleView(activity, theme, actions::onTapOrb, actions::onSwipeDismissBubble);
        quickPillView = new AiOrbQuickPillView(activity, theme, new AiOrbQuickPillView.ActionListener() {
            @Override
            public void onTogglePause() {
                restoreBubbleFromLastState();
                actions.onTogglePause();
            }

            @Override
            public void onToggleMute() {
                restoreBubbleFromLastState();
                actions.onToggleMute();
            }

            @Override
            public void onInterrupt() {
                restoreBubbleFromLastState();
                actions.onInterrupt();
            }

            @Override
            public void onStopSession() {
                actions.onStopSession();
            }
        });

        orbView = new AiAvatarOrbView(activity);
        orbView.setContentDescription(activity.getString(R.string.ai_floating_orb_desc));
        installGestures(orbView);

        rebuildOrder(dock.dockedRight);
    }

    public void render(@NonNull OrbUiState state) {
        lastUiState = state;
        if (!state.isVisible()) {
            detach();
            return;
        }
        currentMuted = state.muted();
        currentPaused = state.paused();
        ensureAttached();
        orbView.setOrbState(state.visualState(), state.hasVideo(), state.audioLevel());
        if (quickPillView.isShowing()) {
            bubbleView.render(state.visualState(), null, false, null, false);
        } else {
            bubbleView.render(
                    state.visualState(),
                    state.userBubbleText(),
                    state.userBubbleVisible(),
                    state.assistantBubbleText(),
                    state.assistantBubbleVisible());
        }
    }

    private void hideQuickPillAndRestoreBubble() {
        if (!quickPillView.isShowing()) {
            return;
        }
        quickPillView.hide();
        restoreBubbleFromLastState();
    }

    private void restoreBubbleFromLastState() {
        OrbUiState state = lastUiState;
        if (state != null && state.isVisible()) {
            bubbleView.render(
                    state.visualState(),
                    state.userBubbleText(),
                    state.userBubbleVisible(),
                    state.assistantBubbleText(),
                    state.assistantBubbleVisible());
        }
    }

    public void detach() {
        mainHandler.removeCallbacksAndMessages(null);
        quickPillView.hide();
        if (!attached) {
            return;
        }
        attached = false;
        container.animate().cancel();
        if (container.getParent() instanceof ViewGroup parent) {
            parent.removeView(container);
        }
    }

    private void ensureAttached() {
        if (attached || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        View decor = activity.getWindow() != null ? activity.getWindow().getDecorView() : null;
        if (!(decor instanceof ViewGroup root)) {
            return;
        }
        View stale = root.findViewWithTag(TAG_HOST);
        if (stale != null && stale != container) {
            root.removeView(stale);
        }
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.TOP | (dock.dockedRight ? Gravity.END : Gravity.START));
        int edgeMargin = theme.dp(EDGE_MARGIN_DP);
        lp.leftMargin = edgeMargin;
        lp.rightMargin = edgeMargin;
        root.addView(container, lp);
        attached = true;

        container.post(() -> {
            if (!attached) {
                return;
            }
            int[] bounds = computeVerticalBounds(root);
            int minTop = bounds[0];
            int maxTop = bounds[1];
            int top = Math.round(minTop + (maxTop - minTop) * clamp(dock.yFraction, 0f, 1f));
            FrameLayout.LayoutParams updated = (FrameLayout.LayoutParams) container.getLayoutParams();
            updated.topMargin = top;
            container.setLayoutParams(updated);
        });
    }

    private void rebuildOrder(boolean rightDocked) {
        layoutRightOrder = rightDocked;
        bubbleView.setDockSide(rightDocked);
        container.removeAllViews();
        int gap = theme.dp(BUBBLE_GAP_DP);
        LinearLayout.LayoutParams sideLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        LinearLayout.LayoutParams pillLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        LinearLayout.LayoutParams orbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        if (rightDocked) {
            sideLp.setMarginEnd(gap);
            pillLp.setMarginEnd(gap);
            container.addView(bubbleView, sideLp);
            container.addView(quickPillView, pillLp);
            container.addView(orbView, orbLp);
        } else {
            sideLp.setMarginStart(gap);
            pillLp.setMarginStart(gap);
            container.addView(orbView, orbLp);
            container.addView(quickPillView, pillLp);
            container.addView(bubbleView, sideLp);
        }
    }

    private void installGestures(@NonNull View dragHandle) {
        final float touchSlop = theme.dpf(8f);
        dragHandle.setOnTouchListener(new View.OnTouchListener() {
            private float downRawX;
            private float downRawY;
            private float startTx;
            private float startTy;
            private boolean dragging;
            private boolean longPressTriggered;

            private final Runnable longPressTask = () -> {
                if (!dragging) {
                    longPressTriggered = true;
                    dragHandle.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
                    if (quickPillView.isShowing()) {
                        hideQuickPillAndRestoreBubble();
                    } else {
                        bubbleView.render(OrbVisualState.HIDDEN, null, false, null, false);
                        quickPillView.show(currentMuted, currentPaused);
                    }
                }
            };

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN -> {
                        container.animate().cancel();
                        downRawX = e.getRawX();
                        downRawY = e.getRawY();
                        startTx = container.getTranslationX();
                        startTy = container.getTranslationY();
                        dragging = false;
                        longPressTriggered = false;
                        mainHandler.postDelayed(longPressTask, LONG_PRESS_MS);
                        return true;
                    }
                    case MotionEvent.ACTION_MOVE -> {
                        float dx = e.getRawX() - downRawX;
                        float dy = e.getRawY() - downRawY;
                        if (!dragging && Math.hypot(dx, dy) > touchSlop) {
                            dragging = true;
                            mainHandler.removeCallbacks(longPressTask);
                            hideQuickPillAndRestoreBubble();
                        }
                        if (dragging) {
                            container.setTranslationX(startTx + dx);
                            container.setTranslationY(startTy + dy);
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP -> {
                        mainHandler.removeCallbacks(longPressTask);
                        if (dragging) {
                            snapToNearestEdge();
                        } else if (!longPressTriggered) {
                            if (quickPillView.isShowing()) {
                                hideQuickPillAndRestoreBubble();
                            } else {
                                actions.onTapOrb();
                            }
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_CANCEL -> {
                        mainHandler.removeCallbacks(longPressTask);
                        if (dragging) {
                            snapToNearestEdge();
                        }
                        return true;
                    }
                    default -> {
                        return false;
                    }
                }
            }
        });
    }

    private void snapToNearestEdge() {
        if (!(container.getParent() instanceof ViewGroup root)) {
            return;
        }
        int parentW = root.getWidth();
        int parentH = root.getHeight();
        if (parentW <= 0 || parentH <= 0) {
            return;
        }
        int[] orbLoc = new int[2];
        orbView.getLocationInWindow(orbLoc);
        float orbCenterX = orbLoc[0] + orbView.getWidth() * 0.5f;
        boolean dockRight = orbCenterX >= parentW * 0.5f;

        float currentTop = container.getTop() + container.getTranslationY();
        int[] bounds = computeVerticalBounds(root);
        int minTop = bounds[0];
        int maxTop = bounds[1];
        int clampedTop = Math.round(clamp(currentTop, minTop, maxTop));

        dock.dockedRight = dockRight;
        dock.yFraction = maxTop > minTop ? (clampedTop - minTop) / (float) (maxTop - minTop) : 0.22f;

        if (dockRight != layoutRightOrder) {
            rebuildOrder(dockRight);
        }

        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) container.getLayoutParams();
        lp.gravity = Gravity.TOP | (dockRight ? Gravity.END : Gravity.START);
        lp.topMargin = clampedTop;
        container.setLayoutParams(lp);

        container.animate()
                .translationX(0f)
                .translationY(0f)
                .setDuration(240L)
                .setInterpolator(new DecelerateInterpolator(2.0f))
                .start();
    }

    @NonNull
    private int[] computeVerticalBounds(@NonNull View root) {
        int parentH = root.getHeight();
        WindowInsetsCompat rootInsets = ViewCompat.getRootWindowInsets(root);
        int topInset = 0;
        int bottomInset = 0;
        if (rootInsets != null) {
            Insets topBars = rootInsets.getInsets(
                    WindowInsetsCompat.Type.statusBars() | WindowInsetsCompat.Type.displayCutout());
            Insets bottomBars = rootInsets.getInsets(
                    WindowInsetsCompat.Type.navigationBars() | WindowInsetsCompat.Type.ime());
            topInset = topBars.top;
            bottomInset = bottomBars.bottom;
        }
        int minTop = Math.max(topInset + theme.dp(12f), theme.dp(56f));
        int maxTop = Math.max(minTop, parentH - container.getHeight() - bottomInset - theme.dp(24f));
        return new int[]{minTop, maxTop};
    }

    private static float clamp(float value, float min, float max) {
        return Math.max(min, Math.min(max, value));
    }
}
