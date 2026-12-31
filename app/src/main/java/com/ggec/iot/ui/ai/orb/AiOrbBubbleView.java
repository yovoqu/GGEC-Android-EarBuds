package com.ggec.iot.ui.ai.orb;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import com.ggec.iot.R;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotionSpecs;

/**
 * 悬浮球旁边的上下双气泡组件（独立锚定浮层）：
 * <ul>
 *   <li>上方：用户消息气泡（由 AI 设置开关控制，默认开启，仅当存在当前轮用户文本时显示）；</li>
 *   <li>下方：助手回复气泡（支持 14 态主题色、最多 3 行回复文本）；</li>
 *   <li>锚点定位与动效偏移严格解耦：气泡以悬浮球停靠侧为生长轴心顺滑绽放/收起，永不挤压或拖动球体位置；</li>
 *   <li>支持点击展开全屏通话，以及带透明度衰减与速度感知的侧滑关闭。</li>
 * </ul>
 */
final class AiOrbBubbleView extends LinearLayout {

    private static final float MAX_WIDTH_DP = 232f;
    private static final float SWIPE_DISMISS_DP = 44f;
    private static final float SWIPE_FLING_VELOCITY_DP = 680f;
    private static final float COLLAPSED_SCALE = 0.88f;

    private final AiTheme theme;

    // 上方用户气泡
    private final LinearLayout userBubble;
    private final TextView userBodyText;

    // 下方助手气泡
    private final LinearLayout assistantBubble;
    private final View statusDot;
    private final TextView statusLabel;
    private final TextView assistantBodyText;
    private final GradientDrawable assistantBg;
    private final GradientDrawable dotDrawable;

    @Nullable
    private String lastUserText;
    @Nullable
    private String lastAssistantText;
    @Nullable
    private OrbVisualState lastState;
    @Nullable
    private Runnable onBoundsChangedListener;

    private float anchorX;
    private float anchorY;
    private float enterOffsetX;
    private float enterOffsetY;
    private float swipeOffsetX;
    private float revealProgress;
    private boolean targetVisible;

    @Nullable
    private ValueAnimator revealAnimator;
    @Nullable
    private ValueAnimator swipeAnimator;

    AiOrbBubbleView(
            @NonNull Context context,
            @NonNull AiTheme theme,
            @NonNull Runnable onTap,
            @NonNull Runnable onSwipeDismiss) {
        super(context);
        this.theme = theme;
        setOrientation(VERTICAL);
        setGravity(Gravity.END);
        setClipChildren(false);
        setClipToPadding(false);

        // ---- 上方：用户消息气泡 ----
        userBubble = new LinearLayout(context);
        userBubble.setOrientation(VERTICAL);
        userBubble.setPadding(theme.dp(11f), theme.dp(7f), theme.dp(11f), theme.dp(7f));
        userBubble.setElevation(theme.dpf(6f));
        GradientDrawable userBg = new GradientDrawable();
        userBg.setColor(ColorUtils.setAlphaComponent(theme.brand, 0xE6));
        userBg.setCornerRadius(theme.dpf(14f));
        userBubble.setBackground(userBg);

        TextView userLabel = theme.text(10f, ColorUtils.setAlphaComponent(0xFFFFFFFF, 0xCC), AiTheme.Weight.MEDIUM);
        userLabel.setSingleLine(true);
        userLabel.setText(R.string.ai_orb_user_label);
        userBubble.addView(userLabel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        userBodyText = theme.text(AiTheme.TEXT_CAPTION, 0xFFFFFFFF, AiTheme.Weight.REGULAR);
        userBodyText.setMaxLines(2);
        userBodyText.setEllipsize(TextUtils.TruncateAt.END);
        userBodyText.setMaxWidth(theme.dp(MAX_WIDTH_DP));
        LinearLayout.LayoutParams userBodyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        userBodyLp.topMargin = theme.dp(2f);
        userBubble.addView(userBodyText, userBodyLp);

        LinearLayout.LayoutParams userCardLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        userCardLp.bottomMargin = theme.dp(5f);
        userBubble.setVisibility(GONE);
        addView(userBubble, userCardLp);

        // ---- 下方：助手回复气泡 ----
        assistantBubble = new LinearLayout(context);
        assistantBubble.setOrientation(VERTICAL);
        assistantBubble.setPadding(theme.dp(12f), theme.dp(9f), theme.dp(12f), theme.dp(9f));
        assistantBubble.setElevation(theme.dpf(8f));

        assistantBg = new GradientDrawable();
        assistantBg.setColor(ColorUtils.setAlphaComponent(theme.cardElevated, 0xF2));
        assistantBg.setCornerRadius(theme.dpf(16f));
        assistantBg.setStroke(Math.max(1, theme.dp(1f)), theme.brandBorder);
        assistantBubble.setBackground(assistantBg);

        LinearLayout headerRow = new LinearLayout(context);
        headerRow.setOrientation(HORIZONTAL);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);

        statusDot = new View(context);
        dotDrawable = new GradientDrawable();
        dotDrawable.setShape(GradientDrawable.OVAL);
        dotDrawable.setColor(theme.brand);
        statusDot.setBackground(dotDrawable);
        int dotSize = theme.dp(6f);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dotSize, dotSize);
        dotLp.setMarginEnd(theme.dp(6f));
        headerRow.addView(statusDot, dotLp);

        statusLabel = theme.text(11f, theme.text3, AiTheme.Weight.MEDIUM);
        statusLabel.setSingleLine(true);
        headerRow.addView(statusLabel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        assistantBubble.addView(headerRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        assistantBodyText = theme.text(AiTheme.TEXT_CAPTION, theme.text1, AiTheme.Weight.REGULAR);
        assistantBodyText.setMaxLines(3);
        assistantBodyText.setEllipsize(TextUtils.TruncateAt.END);
        assistantBodyText.setMaxWidth(theme.dp(MAX_WIDTH_DP));
        LinearLayout.LayoutParams bodyLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bodyLp.topMargin = theme.dp(3f);
        assistantBubble.addView(assistantBodyText, bodyLp);

        assistantBubble.setVisibility(GONE);
        addView(assistantBubble, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        installTouchGestures(onTap, onSwipeDismiss);
        setVisibility(GONE);
    }

    void setOnBoundsChangedListener(@Nullable Runnable listener) {
        this.onBoundsChangedListener = listener;
    }

    void applySatelliteLayout(@NonNull OrbDockGeometry.SatelliteLayout layout) {
        this.anchorX = layout.x();
        this.anchorY = layout.y();
        this.enterOffsetX = layout.enterOffsetX();
        this.enterOffsetY = layout.enterOffsetY();
        int desiredGravity = layout.alignCenter()
                ? Gravity.CENTER_HORIZONTAL
                : (layout.alignRight() ? Gravity.END : Gravity.START);
        if (getGravity() != desiredGravity) {
            setGravity(desiredGravity);
        }
        setPivotX(layout.pivotX());
        setPivotY(layout.pivotY());
        applyVisualTransform();
    }

    void hideImmediately() {
        cancelAnimators();
        targetVisible = false;
        revealProgress = 0f;
        swipeOffsetX = 0f;
        lastUserText = null;
        lastAssistantText = null;
        setVisibility(GONE);
        userBubble.setVisibility(GONE);
        assistantBubble.setVisibility(GONE);
    }

    void cancelAnimators() {
        if (revealAnimator != null) {
            revealAnimator.cancel();
            revealAnimator = null;
        }
        if (swipeAnimator != null) {
            swipeAnimator.cancel();
            swipeAnimator = null;
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (onBoundsChangedListener != null && (w != oldw || h != oldh)) {
            onBoundsChangedListener.run();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        cancelAnimators();
        super.onDetachedFromWindow();
    }

    void render(
            @NonNull OrbVisualState state,
            @Nullable String userText,
            boolean showUser,
            @Nullable String assistantText,
            boolean showAssistant) {
        String uTrim = userText == null ? "" : userText.trim();
        String aTrim = assistantText == null ? "" : assistantText.trim();
        boolean visibleUser = showUser && !uTrim.isEmpty();
        boolean visibleAssistant = showAssistant && !aTrim.isEmpty();
        boolean visibleAny = visibleUser || visibleAssistant;

        if (!visibleAny) {
            lastUserText = null;
            lastAssistantText = null;
            if (getVisibility() == VISIBLE && targetVisible) {
                animateReveal(false);
            }
            return;
        }

        if (visibleUser) {
            if (!uTrim.equals(lastUserText)) {
                lastUserText = uTrim;
                userBodyText.setText(uTrim);
            }
            userBubble.setVisibility(VISIBLE);
        } else {
            lastUserText = null;
            userBubble.setVisibility(GONE);
        }

        if (visibleAssistant) {
            if (lastState != state) {
                lastState = state;
                int accent = accentFor(state);
                dotDrawable.setColor(accent);
                assistantBg.setStroke(Math.max(1, theme.dp(1f)),
                        ColorUtils.setAlphaComponent(accent, 0x66));
                statusLabel.setText(labelFor(state));
            }
            if (!aTrim.equals(lastAssistantText)) {
                lastAssistantText = aTrim;
                assistantBodyText.setText(aTrim);
            }
            assistantBubble.setVisibility(VISIBLE);
        } else {
            lastAssistantText = null;
            assistantBubble.setVisibility(GONE);
        }

        if (swipeAnimator != null) {
            swipeAnimator.cancel();
            swipeAnimator = null;
        }
        swipeOffsetX = 0f;

        if (getVisibility() != VISIBLE || !targetVisible || revealProgress < 0.999f) {
            if (getVisibility() != VISIBLE) {
                revealProgress = 0f;
                setVisibility(VISIBLE);
                applyVisualTransform();
            }
            animateReveal(true);
        } else {
            applyVisualTransform();
        }
    }

    private void animateReveal(boolean show) {
        targetVisible = show;
        if (revealAnimator != null) {
            revealAnimator.cancel();
            revealAnimator = null;
        }
        float to = show ? 1f : 0f;
        if (!ValueAnimator.areAnimatorsEnabled() || !isAttachedToWindow()) {
            revealProgress = to;
            applyVisualTransform();
            if (!show) {
                swipeOffsetX = 0f;
                setVisibility(GONE);
                userBubble.setVisibility(GONE);
                assistantBubble.setVisibility(GONE);
            }
            return;
        }
        float from = revealProgress;
        ValueAnimator anim = ValueAnimator.ofFloat(from, to);
        anim.setDuration(show ? 190L : AppTokens.DURATION_XS);
        anim.setInterpolator(show
                ? AppMotionSpecs.Curves.EMPHASIZED_DECELERATE
                : AppMotionSpecs.Curves.EMPHASIZED_ACCELERATE);
        final boolean[] cancelled = {false};
        anim.addUpdateListener(a -> {
            revealProgress = (float) a.getAnimatedValue();
            applyVisualTransform();
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled[0] = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (revealAnimator == animation) {
                    revealAnimator = null;
                }
                if (cancelled[0]) {
                    return;
                }
                revealProgress = to;
                applyVisualTransform();
                if (!show && !targetVisible) {
                    swipeOffsetX = 0f;
                    setVisibility(GONE);
                    userBubble.setVisibility(GONE);
                    assistantBubble.setVisibility(GONE);
                }
            }
        });
        revealAnimator = anim;
        anim.start();
    }

    private void applyVisualTransform() {
        float inv = 1f - revealProgress;
        float scale = COLLAPSED_SCALE + (1f - COLLAPSED_SCALE) * revealProgress;
        float dismissThreshold = Math.max(1f, theme.dpf(SWIPE_DISMISS_DP) * 2.2f);
        float swipeFade = 1f - Math.min(0.7f, (Math.abs(swipeOffsetX) / dismissThreshold) * 0.7f);
        setAlpha(Math.max(0f, Math.min(1f, revealProgress * swipeFade)));
        setScaleX(scale);
        setScaleY(scale);
        setTranslationX(anchorX + enterOffsetX * inv + swipeOffsetX);
        setTranslationY(anchorY + enterOffsetY * inv);
    }

    private void installTouchGestures(@NonNull Runnable onTap, @NonNull Runnable onSwipeDismiss) {
        final float dismissThreshold = theme.dpf(SWIPE_DISMISS_DP);
        final float flingThreshold = theme.dpf(SWIPE_FLING_VELOCITY_DP);
        final float tapSlop = theme.dpf(8f);
        setOnTouchListener(new OnTouchListener() {
            private float downX;
            private float downY;
            private boolean swiping;
            @Nullable
            private VelocityTracker velocityTracker;

            @Override
            public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN -> {
                        if (swipeAnimator != null) {
                            swipeAnimator.cancel();
                            swipeAnimator = null;
                        }
                        downX = e.getRawX();
                        downY = e.getRawY();
                        swiping = false;
                        recycleTracker();
                        velocityTracker = VelocityTracker.obtain();
                        velocityTracker.addMovement(e);
                        return true;
                    }
                    case MotionEvent.ACTION_MOVE -> {
                        if (velocityTracker != null) {
                            velocityTracker.addMovement(e);
                        }
                        float dx = e.getRawX() - downX;
                        if (Math.abs(dx) > tapSlop) {
                            swiping = true;
                            swipeOffsetX = dx * 0.72f;
                            applyVisualTransform();
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_UP -> {
                        float vx = 0f;
                        if (velocityTracker != null) {
                            velocityTracker.addMovement(e);
                            velocityTracker.computeCurrentVelocity(1000);
                            vx = velocityTracker.getXVelocity();
                            recycleTracker();
                        }
                        float dx = e.getRawX() - downX;
                        float dy = e.getRawY() - downY;
                        boolean dismissByDistance = swiping && Math.abs(dx) >= dismissThreshold;
                        boolean dismissByFling = swiping && Math.abs(vx) >= flingThreshold
                                && Math.signum(vx) == Math.signum(dx);
                        if (dismissByDistance || dismissByFling) {
                            animateSwipeDismiss(dx >= 0f ? 1f : -1f, onSwipeDismiss);
                        } else if (!swiping && Math.hypot(dx, dy) <= tapSlop) {
                            onTap.run();
                        } else {
                            animateSwipeSpringBack();
                        }
                        return true;
                    }
                    case MotionEvent.ACTION_CANCEL -> {
                        recycleTracker();
                        animateSwipeSpringBack();
                        return true;
                    }
                    default -> {
                        return false;
                    }
                }
            }

            private void recycleTracker() {
                if (velocityTracker != null) {
                    velocityTracker.recycle();
                    velocityTracker = null;
                }
            }
        });
    }

    private void animateSwipeSpringBack() {
        if (swipeAnimator != null) {
            swipeAnimator.cancel();
            swipeAnimator = null;
        }
        if (Math.abs(swipeOffsetX) < 0.5f || !ValueAnimator.areAnimatorsEnabled()) {
            swipeOffsetX = 0f;
            applyVisualTransform();
            return;
        }
        ValueAnimator anim = ValueAnimator.ofFloat(swipeOffsetX, 0f);
        anim.setDuration(180L);
        anim.setInterpolator(AppMotionSpecs.Curves.EMPHASIZED_DECELERATE);
        anim.addUpdateListener(a -> {
            swipeOffsetX = (float) a.getAnimatedValue();
            applyVisualTransform();
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (swipeAnimator == animation) {
                    swipeAnimator = null;
                }
            }
        });
        swipeAnimator = anim;
        anim.start();
    }

    private void animateSwipeDismiss(float dirSign, @NonNull Runnable onSwipeDismiss) {
        if (swipeAnimator != null) {
            swipeAnimator.cancel();
            swipeAnimator = null;
        }
        if (!ValueAnimator.areAnimatorsEnabled()) {
            swipeOffsetX = 0f;
            onSwipeDismiss.run();
            return;
        }
        float targetOffset = swipeOffsetX + dirSign * theme.dpf(56f);
        ValueAnimator anim = ValueAnimator.ofFloat(swipeOffsetX, targetOffset);
        anim.setDuration(AppTokens.DURATION_XS);
        anim.setInterpolator(AppMotionSpecs.Curves.EMPHASIZED_ACCELERATE);
        final boolean[] cancelled = {false};
        anim.addUpdateListener(a -> {
            swipeOffsetX = (float) a.getAnimatedValue();
            applyVisualTransform();
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled[0] = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (swipeAnimator == animation) {
                    swipeAnimator = null;
                }
                if (!cancelled[0]) {
                    onSwipeDismiss.run();
                }
            }
        });
        swipeAnimator = anim;
        anim.start();
    }

    private int accentFor(@NonNull OrbVisualState state) {
        return switch (state) {
            case CONNECTED_READY -> 0xFF2CE5A7;
            case VISUAL_OBSERVING -> 0xFF2EF2CE;
            case SILENT_LISTENING -> 0xFF38B6C8;
            case THINKING -> 0xFFB080FF;
            case SUSPENDED -> theme.warning;
            case ERROR -> 0xFFE5534B;
            case LISTENING_ACTIVE, SPEAKING, CONNECTING, WAKING -> theme.brand;
            case MUTED, PAUSED, IDLE_READY, WAKEUP_STANDBY, ENDED, HIDDEN -> theme.text3;
        };
    }

    @NonNull
    private String labelFor(@NonNull OrbVisualState state) {
        Context c = getContext();
        return switch (state) {
            case SPEAKING -> c.getString(R.string.ai_orb_state_speaking);
            case THINKING -> c.getString(R.string.ai_orb_state_thinking);
            case LISTENING_ACTIVE -> c.getString(R.string.ai_orb_state_listening);
            case VISUAL_OBSERVING -> c.getString(R.string.ai_orb_state_watching);
            case SILENT_LISTENING -> c.getString(R.string.ai_orb_state_silent_listening);
            case CONNECTED_READY -> c.getString(R.string.ai_orb_state_connected_ready);
            case WAKEUP_STANDBY -> c.getString(R.string.ai_orb_state_standby);
            case WAKING -> c.getString(R.string.ai_orb_state_waking);
            case CONNECTING -> c.getString(R.string.ai_orb_state_connecting);
            case SUSPENDED -> c.getString(R.string.ai_orb_state_reconnecting);
            case MUTED -> c.getString(R.string.ai_orb_state_muted);
            case PAUSED -> c.getString(R.string.ai_call_phase_paused);
            case ENDED -> c.getString(R.string.ai_orb_state_ended);
            case ERROR -> c.getString(R.string.ai_orb_state_error);
            default -> c.getString(R.string.ai_orb_state_listening);
        };
    }
}
