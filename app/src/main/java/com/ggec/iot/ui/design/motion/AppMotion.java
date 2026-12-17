package com.ggec.iot.ui.design.motion;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.content.Context;
import android.view.MotionEvent;
import android.view.View;
import android.widget.TextView;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;

import com.ggec.iot.R;
import com.ggec.iot.ui.design.AppTokens;
import com.yohu.youi.api.animation.core.YoMotion;

import java.util.List;

/**
 * 全应用动效统一高层入口。
 *
 * <p>收敛系统动效策略接入、轻弹按压反馈、可见性渐显/缩放渐显、页面级交叉淡入切换、
 * 交错入场与文本颜色平滑过渡。</p>
 */
public final class AppMotion {

    private static final int MAX_STAGGER_STEPS = 8;

    private AppMotion() {
    }

    /** 接入 YoUI 系统动效策略（省电/减弱动效/帧率提示）。 */
    public static void install(@NonNull Context context) {
        YoMotion.attachSystemPolicy(context.getApplicationContext());
    }

    public static void attachPressFeedback(@NonNull View view, float pressedScale) {
        attachPressFeedback(view, view, pressedScale);
    }

    @SuppressLint("ClickableViewAccessibility")
    public static void attachPressFeedback(@NonNull View touchHost,
                                           @NonNull View visualTarget,
                                           float pressedScale) {
        if (Boolean.TRUE.equals(touchHost.getTag(R.id.tag_press_feedback))) {
            return;
        }
        touchHost.setTag(R.id.tag_press_feedback, Boolean.TRUE);
        touchHost.setOnTouchListener((v, event) -> {
            if (!touchHost.isEnabled() || !touchHost.isClickable()) {
                return false;
            }
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    visualTarget.animate().cancel();
                    visualTarget.animate()
                            .scaleX(pressedScale)
                            .scaleY(pressedScale)
                            .setDuration(AppTokens.DURATION_XS)
                            .setInterpolator(AppMotionSpecs.Curves.SOFT_DECELERATE)
                            .start();
                }
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    visualTarget.animate().cancel();
                    visualTarget.animate()
                            .scaleX(1f)
                            .scaleY(1f)
                            .setDuration(AppTokens.DURATION_FAST)
                            .setInterpolator(AppMotionSpecs.Curves.EMPHASIZED_DECELERATE)
                            .start();
                }
                default -> {
                }
            }
            return false;
        });
        visualTarget.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(@NonNull View v) {
            }

            @Override
            public void onViewDetachedFromWindow(@NonNull View v) {
                v.animate().cancel();
                v.setScaleX(1f);
                v.setScaleY(1f);
            }
        });
    }

    public static void setVisibilityFade(@NonNull View view, boolean visible, boolean animate) {
        setVisibilityAnimated(view, visible, animate, false);
    }

    public static void setVisibilityScaleFade(@NonNull View view, boolean visible, boolean animate) {
        setVisibilityAnimated(view, visible, animate, true);
    }

    private static void setVisibilityAnimated(@NonNull View view,
                                              boolean visible,
                                              boolean animate,
                                              boolean withScale) {
        Boolean targetTag = visible ? Boolean.TRUE : Boolean.FALSE;
        Object currentTag = view.getTag(R.id.tag_visibility_animator);
        boolean currentlyVisible = view.getVisibility() == View.VISIBLE;

        if (!animate || !view.isAttachedToWindow() || !view.isLaidOut()) {
            view.animate().cancel();
            view.setTag(R.id.tag_visibility_animator, targetTag);
            view.setVisibility(visible ? View.VISIBLE : View.GONE);
            view.setAlpha(1f);
            view.setScaleX(1f);
            view.setScaleY(1f);
            return;
        }

        if (targetTag.equals(currentTag) && currentlyVisible == visible) {
            return;
        }
        if (currentTag == null && currentlyVisible == visible) {
            view.setTag(R.id.tag_visibility_animator, targetTag);
            if (visible) {
                view.setAlpha(1f);
                view.setScaleX(1f);
                view.setScaleY(1f);
            }
            return;
        }

        view.setTag(R.id.tag_visibility_animator, targetTag);
        view.animate().cancel();

        if (visible) {
            if (view.getVisibility() != View.VISIBLE) {
                view.setAlpha(0f);
                if (withScale) {
                    view.setScaleX(0.88f);
                    view.setScaleY(0.88f);
                }
                view.setVisibility(View.VISIBLE);
            }
            view.animate()
                    .alpha(1f)
                    .scaleX(1f)
                    .scaleY(1f)
                    .setDuration(AppTokens.DURATION_NORMAL)
                    .setInterpolator(AppMotionSpecs.Curves.EMPHASIZED_DECELERATE)
                    .withEndAction(() -> {
                        view.setAlpha(1f);
                        view.setScaleX(1f);
                        view.setScaleY(1f);
                    })
                    .start();
        } else {
            if (view.getVisibility() != View.VISIBLE) {
                return;
            }
            view.animate()
                    .alpha(0f)
                    .scaleX(withScale ? 0.88f : 1f)
                    .scaleY(withScale ? 0.88f : 1f)
                    .setDuration(AppTokens.DURATION_FAST)
                    .setInterpolator(AppMotionSpecs.Curves.EMPHASIZED_ACCELERATE)
                    .withEndAction(() -> {
                        if (Boolean.FALSE.equals(view.getTag(R.id.tag_visibility_animator))) {
                            view.setVisibility(View.GONE);
                            view.setAlpha(1f);
                            view.setScaleX(1f);
                            view.setScaleY(1f);
                        }
                    })
                    .start();
        }
    }

    /** 互斥视图切换（如列表 <-> 空态）：旧视图轻淡出，新视图带微位移渐入。 */
    public static void crossfadeSwitch(@NonNull View toShow,
                                       @NonNull View toHide,
                                       boolean animate) {
        if (!animate || !toShow.isAttachedToWindow()) {
            toHide.animate().cancel();
            toHide.setVisibility(View.GONE);
            toHide.setAlpha(1f);
            toHide.setTranslationY(0f);

            toShow.animate().cancel();
            toShow.setVisibility(View.VISIBLE);
            toShow.setAlpha(1f);
            toShow.setTranslationY(0f);
            return;
        }

        if (toHide.getVisibility() == View.VISIBLE) {
            toHide.animate().cancel();
            toHide.animate()
                    .alpha(0f)
                    .setDuration(AppTokens.DURATION_FAST)
                    .setInterpolator(AppMotionSpecs.Curves.EMPHASIZED_ACCELERATE)
                    .withEndAction(() -> {
                        toHide.setVisibility(View.GONE);
                        toHide.setAlpha(1f);
                    })
                    .start();
        } else {
            toHide.setVisibility(View.GONE);
        }

        if (toShow.getVisibility() != View.VISIBLE) {
            float offsetPx = 8f * toShow.getResources().getDisplayMetrics().density;
            toShow.animate().cancel();
            toShow.setAlpha(0f);
            toShow.setTranslationY(offsetPx);
            toShow.setVisibility(View.VISIBLE);
            toShow.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(AppTokens.DURATION_NORMAL)
                    .setInterpolator(AppMotionSpecs.Curves.EMPHASIZED_DECELERATE)
                    .start();
        }
    }

    /** 交错上升淡入，用于空状态层级元素或引导胶囊出场。 */
    public static void staggerEntrance(@NonNull List<View> views,
                                       float offsetDp,
                                       long stepDelayMs) {
        int step = 0;
        for (View child : views) {
            if (child.getVisibility() != View.VISIBLE) {
                continue;
            }
            float offsetPx = offsetDp * child.getResources().getDisplayMetrics().density;
            long delay = AppMotionSpecs.staggerDelayMs(step, stepDelayMs, MAX_STAGGER_STEPS);
            child.animate().cancel();
            child.setAlpha(0f);
            child.setTranslationY(offsetPx);
            child.animate()
                    .alpha(1f)
                    .translationY(0f)
                    .setDuration(AppTokens.DURATION_EMPHASIS)
                    .setStartDelay(delay)
                    .setInterpolator(AppMotionSpecs.Curves.EMPHASIZED_DECELERATE)
                    .start();
            step++;
        }
    }

    public static void animateAlpha(@NonNull View view, float targetAlpha, long durationMs) {
        if (!view.isAttachedToWindow() || !view.isLaidOut() || durationMs <= 0L) {
            view.animate().cancel();
            view.setAlpha(targetAlpha);
            return;
        }
        if (Math.abs(view.getAlpha() - targetAlpha) < 0.01f) {
            return;
        }
        view.animate().cancel();
        view.animate()
                .alpha(targetAlpha)
                .setDuration(durationMs)
                .setInterpolator(AppMotionSpecs.Curves.STANDARD)
                .start();
    }

    public static void animateTextColor(@NonNull TextView view,
                                        @ColorInt int targetColor,
                                        long durationMs) {
        int startColor = view.getCurrentTextColor();
        if (startColor == targetColor) {
            return;
        }
        if (!view.isAttachedToWindow() || !view.isLaidOut() || durationMs <= 0L) {
            view.setTextColor(targetColor);
            return;
        }
        ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(durationMs);
        animator.setInterpolator(AppMotionSpecs.Curves.STANDARD);
        animator.addUpdateListener(anim -> {
            float f = (float) anim.getAnimatedValue();
            view.setTextColor(AppMotionSpecs.lerpColor(startColor, targetColor, f));
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                view.setTextColor(targetColor);
            }
        });
        animator.start();
    }
}
