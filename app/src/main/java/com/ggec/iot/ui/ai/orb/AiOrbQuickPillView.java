package com.ggec.iot.ui.ai.orb;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import com.ggec.iot.R;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.AppMotionSpecs;

/**
 * 悬浮球长按（420ms）呼出的轻量快捷操作胶囊：[暂停/继续 | 静音/取消静音 | 打断 | 结束]。
 *
 * <p>以悬浮球停靠侧为生长轴心顺滑展开与收起，锚点定位与展开动效完全解耦。</p>
 */
final class AiOrbQuickPillView extends LinearLayout {

    interface ActionListener {
        void onTogglePause();

        void onToggleMute();

        void onInterrupt();

        void onStopSession();
    }

    private static final float COLLAPSED_SCALE = 0.84f;

    private final AiTheme theme;
    private final TextView pauseBtn;
    private final TextView muteBtn;

    @Nullable
    private Runnable onBoundsChangedListener;
    @Nullable
    private ValueAnimator revealAnimator;

    private float anchorX;
    private float anchorY;
    private float enterOffsetX;
    private float enterOffsetY;
    private float revealProgress;
    private boolean targetVisible;

    AiOrbQuickPillView(
            @NonNull Context context,
            @NonNull AiTheme theme,
            @NonNull ActionListener listener) {
        super(context);
        this.theme = theme;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setPadding(theme.dp(8f), theme.dp(6f), theme.dp(8f), theme.dp(6f));
        setElevation(theme.dpf(10f));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ColorUtils.setAlphaComponent(theme.cardElevated, 0xF5));
        bg.setCornerRadius(theme.dpf(20f));
        bg.setStroke(Math.max(1, theme.dp(1f)), theme.brandBorder);
        setBackground(bg);

        pauseBtn = makeActionChip(context.getString(R.string.ai_orb_action_pause), theme.text1);
        pauseBtn.setOnClickListener(v -> {
            hide();
            listener.onTogglePause();
        });
        addView(pauseBtn);

        muteBtn = makeActionChip(context.getString(R.string.ai_orb_action_mute), theme.text1);
        muteBtn.setOnClickListener(v -> {
            hide();
            listener.onToggleMute();
        });
        addView(muteBtn);

        TextView interruptBtn = makeActionChip(context.getString(R.string.ai_orb_action_interrupt), theme.brand);
        interruptBtn.setOnClickListener(v -> {
            hide();
            listener.onInterrupt();
        });
        addView(interruptBtn);

        TextView stopBtn = makeActionChip(context.getString(R.string.ai_orb_action_stop), 0xFFD94A38);
        stopBtn.setOnClickListener(v -> {
            hide();
            listener.onStopSession();
        });
        addView(stopBtn);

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
        setPivotX(layout.pivotX());
        setPivotY(layout.pivotY());
        applyVisualTransform();
    }

    void show(boolean currentlyMuted, boolean currentlyPaused) {
        pauseBtn.setText(getContext().getString(
                currentlyPaused ? R.string.ai_orb_action_resume : R.string.ai_orb_action_pause));
        muteBtn.setText(getContext().getString(
                currentlyMuted ? R.string.ai_orb_action_unmute : R.string.ai_orb_action_mute));
        if (getVisibility() != VISIBLE) {
            revealProgress = 0f;
            setVisibility(VISIBLE);
            applyVisualTransform();
        }
        animateReveal(true);
    }

    void hide() {
        if (getVisibility() != VISIBLE || !targetVisible) {
            return;
        }
        animateReveal(false);
    }

    void hideImmediately() {
        if (revealAnimator != null) {
            revealAnimator.cancel();
            revealAnimator = null;
        }
        targetVisible = false;
        revealProgress = 0f;
        setVisibility(GONE);
    }

    boolean isShowing() {
        return targetVisible && getVisibility() == VISIBLE;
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
        if (revealAnimator != null) {
            revealAnimator.cancel();
            revealAnimator = null;
        }
        super.onDetachedFromWindow();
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
                setVisibility(GONE);
            }
            return;
        }
        ValueAnimator anim = ValueAnimator.ofFloat(revealProgress, to);
        anim.setDuration(show ? 200L : AppTokens.DURATION_XS);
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
                    setVisibility(GONE);
                }
            }
        });
        revealAnimator = anim;
        anim.start();
    }

    private void applyVisualTransform() {
        float inv = 1f - revealProgress;
        float scale = COLLAPSED_SCALE + (1f - COLLAPSED_SCALE) * revealProgress;
        setAlpha(Math.max(0f, Math.min(1f, revealProgress)));
        setScaleX(scale);
        setScaleY(scale);
        setTranslationX(anchorX + enterOffsetX * inv);
        setTranslationY(anchorY + enterOffsetY * inv);
    }

    private TextView makeActionChip(@NonNull String label, int textColor) {
        TextView tv = theme.text(12f, textColor, AiTheme.Weight.MEDIUM);
        tv.setText(label);
        tv.setSingleLine(true);
        tv.setClickable(true);
        tv.setPadding(theme.dp(9f), theme.dp(6f), theme.dp(9f), theme.dp(6f));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(theme.dp(2f));
        tv.setLayoutParams(lp);
        AppMotion.attachPressFeedback(tv, AppTokens.PRESS_SCALE_PILL);
        return tv;
    }
}
