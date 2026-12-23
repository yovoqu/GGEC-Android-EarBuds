package com.ggec.iot.ui.design.motion;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.annotation.SuppressLint;
import android.content.Context;
import android.view.MotionEvent;
import android.view.View;
import android.view.animation.Interpolator;
import android.widget.TextView;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.R;
import com.ggec.iot.ui.design.AppTokens;
import com.yohu.youi.api.animation.core.YoMotion;

import java.util.List;

/**
 * 全应用动效统一高层入口。
 *
 * <p>收敛系统动效策略接入、轻弹按压反馈、微脉冲缩放、可见性渐显/缩放渐显、页面级交叉淡入切换、
 * 交错入场与文本颜色/透明度平滑过渡；所有状态驱动动画互相正交，不会相互取消。</p>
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
        if (touchHost.getTag(R.id.tag_press_feedback) instanceof PressState) {
            return;
        }
        PressState state = obtainScaleState(visualTarget);
        if (touchHost != visualTarget) {
            touchHost.setTag(R.id.tag_press_feedback, state);
        }
        touchHost.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> {
                    if (touchHost.isEnabled() && touchHost.isClickable()) {
                        animateScale(visualTarget, state, pressedScale, AppTokens.DURATION_XS,
                                AppMotionSpecs.Curves.SOFT_DECELERATE);
                    }
                }
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (visualTarget.getScaleX() != 1f || visualTarget.getScaleY() != 1f
                            || (state.animator != null && state.animator.isRunning())) {
                        animateScale(visualTarget, state, 1f, AppTokens.DURATION_FAST,
                                AppMotionSpecs.Curves.EMPHASIZED_DECELERATE);
                    }
                }
                default -> {
                }
            }
            return false;
        });
    }

    /** 状态切换时的轻触回弹缩放，统一复用按压通道而不影响透明度动画。 */
    public static void pulseScale(@NonNull View target, float fromScale, long durationMs) {
        PressState state = obtainScaleState(target);
        if (state.animator != null) {
            state.animator.cancel();
            state.animator = null;
        }
        if (!target.isAttachedToWindow() || !target.isLaidOut() || durationMs <= 0L) {
            target.setScaleX(1f);
            target.setScaleY(1f);
            return;
        }
        target.setScaleX(fromScale);
        target.setScaleY(fromScale);
        animateScale(target, state, 1f, durationMs, AppMotionSpecs.Curves.EMPHASIZED_DECELERATE);
    }

    /** 失败反馈的轻微水平阻尼抖动（独立于透明度/缩放通道，离屏自动复原）。 */
    public static void shakeError(@NonNull View target) {
        if (!target.isAttachedToWindow() || !target.isLaidOut()
                || !ValueAnimator.areAnimatorsEnabled()) {
            target.setTranslationX(0f);
            return;
        }
        ShakeState state = obtainShakeState(target);
        if (state.animator != null) {
            state.animator.cancel();
            state.animator = null;
        }
        float d = target.getResources().getDisplayMetrics().density;
        ValueAnimator animator = ValueAnimator.ofFloat(
                0f, -6f * d, 6f * d, -4f * d, 3f * d, -1.5f * d, 0f);
        animator.setDuration(320L);
        animator.setInterpolator(AppMotionSpecs.Curves.STANDARD);
        animator.addUpdateListener(anim -> target.setTranslationX((float) anim.getAnimatedValue()));
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (state.animator == animation) {
                    state.animator = null;
                }
                target.setTranslationX(0f);
            }
        });
        state.animator = animator;
        animator.start();
    }

    public static void setVisibilityFade(@NonNull View view, boolean visible, boolean animate) {
        setVisibilityAnimated(view, visible, animate, false, View.GONE);
    }

    public static void setVisibilityScaleFade(@NonNull View view, boolean visible, boolean animate) {
        setVisibilityAnimated(view, visible, animate, true, View.GONE);
    }

    public static void setVisibilityFadeInvisible(@NonNull View view,
                                                  boolean visible,
                                                  boolean animate,
                                                  boolean withScale) {
        setVisibilityAnimated(view, visible, animate, withScale, View.INVISIBLE);
    }

    private static void setVisibilityAnimated(@NonNull View view,
                                              boolean visible,
                                              boolean animate,
                                              boolean withScale,
                                              int hiddenVisibility) {
        Boolean targetTag = visible ? Boolean.TRUE : Boolean.FALSE;
        Object currentTag = view.getTag(R.id.tag_visibility_animator);
        boolean currentlyVisible = view.getVisibility() == View.VISIBLE;

        if (!animate || !view.isAttachedToWindow() || !view.isLaidOut()) {
            view.animate().cancel();
            view.setTag(R.id.tag_visibility_animator, targetTag);
            view.setVisibility(visible ? View.VISIBLE : hiddenVisibility);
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
                        if (Boolean.TRUE.equals(view.getTag(R.id.tag_visibility_animator))) {
                            view.setAlpha(1f);
                            view.setScaleX(1f);
                            view.setScaleY(1f);
                        }
                    })
                    .start();
        } else {
            if (view.getVisibility() != View.VISIBLE) {
                view.setVisibility(hiddenVisibility);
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
                            view.setVisibility(hiddenVisibility);
                            view.setAlpha(1f);
                            view.setScaleX(1f);
                            view.setScaleY(1f);
                        }
                    })
                    .start();
        }
    }

    /** 互斥视图切换（如列表 <-> 空态）：旧视图轻淡出，新视图带微位移渐入（支持飞行中反转无竞态）。 */
    public static void crossfadeSwitch(@NonNull View toShow,
                                       @NonNull View toHide,
                                       boolean animate) {
        if (!animate || !toShow.isAttachedToWindow()) {
            toHide.animate().cancel();
            toHide.setTag(R.id.tag_visibility_animator, Boolean.FALSE);
            toHide.setVisibility(View.GONE);
            toHide.setAlpha(1f);
            toHide.setTranslationY(0f);

            toShow.animate().cancel();
            toShow.setTag(R.id.tag_visibility_animator, Boolean.TRUE);
            toShow.setVisibility(View.VISIBLE);
            toShow.setAlpha(1f);
            toShow.setTranslationY(0f);
            return;
        }

        toHide.setTag(R.id.tag_visibility_animator, Boolean.FALSE);
        toHide.animate().cancel();
        if (toHide.getVisibility() == View.VISIBLE) {
            toHide.animate()
                    .alpha(0f)
                    .setDuration(AppTokens.DURATION_FAST)
                    .setInterpolator(AppMotionSpecs.Curves.EMPHASIZED_ACCELERATE)
                    .withEndAction(() -> {
                        if (Boolean.FALSE.equals(toHide.getTag(R.id.tag_visibility_animator))) {
                            toHide.setVisibility(View.GONE);
                            toHide.setAlpha(1f);
                            toHide.setTranslationY(0f);
                        }
                    })
                    .start();
        } else {
            toHide.setVisibility(View.GONE);
            toHide.setAlpha(1f);
            toHide.setTranslationY(0f);
        }

        Object prevShowTag = toShow.getTag(R.id.tag_visibility_animator);
        toShow.setTag(R.id.tag_visibility_animator, Boolean.TRUE);
        if (toShow.getVisibility() == View.VISIBLE && Boolean.TRUE.equals(prevShowTag)
                && toShow.getAlpha() >= 0.99f && Math.abs(toShow.getTranslationY()) < 0.5f) {
            return;
        }
        toShow.animate().cancel();
        if (toShow.getVisibility() != View.VISIBLE) {
            float offsetPx = 8f * toShow.getResources().getDisplayMetrics().density;
            toShow.setAlpha(0f);
            toShow.setTranslationY(offsetPx);
            toShow.setVisibility(View.VISIBLE);
        }
        toShow.animate()
                .alpha(1f)
                .translationY(0f)
                .setDuration(AppTokens.DURATION_NORMAL)
                .setInterpolator(AppMotionSpecs.Curves.EMPHASIZED_DECELERATE)
                .withEndAction(() -> {
                    if (Boolean.TRUE.equals(toShow.getTag(R.id.tag_visibility_animator))) {
                        toShow.setAlpha(1f);
                        toShow.setTranslationY(0f);
                    }
                })
                .start();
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
        AlphaState state = obtainAlphaState(view);
        if (state.animator != null && state.animator.isRunning()
                && Math.abs(state.targetAlpha - targetAlpha) < 0.005f) {
            return;
        }
        if (state.animator == null && Math.abs(view.getAlpha() - targetAlpha) < 0.005f) {
            return;
        }
        if (state.animator != null) {
            state.animator.cancel();
            state.animator = null;
        }
        if (!view.isAttachedToWindow() || !view.isLaidOut() || durationMs <= 0L) {
            state.targetAlpha = targetAlpha;
            view.setAlpha(targetAlpha);
            return;
        }
        float startAlpha = view.getAlpha();
        state.targetAlpha = targetAlpha;
        ValueAnimator animator = ValueAnimator.ofFloat(startAlpha, targetAlpha);
        animator.setDuration(durationMs);
        animator.setInterpolator(AppMotionSpecs.Curves.STANDARD);
        final boolean[] cancelled = {false};
        animator.addUpdateListener(anim -> view.setAlpha((float) anim.getAnimatedValue()));
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled[0] = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (state.animator == animation) {
                    state.animator = null;
                }
                if (!cancelled[0]) {
                    view.setAlpha(targetAlpha);
                }
            }
        });
        state.animator = animator;
        animator.start();
    }

    public static void animateTextColor(@NonNull TextView view,
                                        @ColorInt int targetColor,
                                        long durationMs) {
        TextColorState state = obtainTextColorState(view);
        int startColor = view.getCurrentTextColor();
        if (state.animator != null && state.animator.isRunning()
                && state.targetColor == targetColor) {
            return;
        }
        if (state.animator == null && startColor == targetColor) {
            return;
        }
        if (state.animator != null) {
            state.animator.cancel();
            state.animator = null;
        }
        if (!view.isAttachedToWindow() || !view.isLaidOut() || durationMs <= 0L) {
            state.targetColor = targetColor;
            view.setTextColor(targetColor);
            return;
        }
        state.targetColor = targetColor;
        ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(durationMs);
        animator.setInterpolator(AppMotionSpecs.Curves.STANDARD);
        final boolean[] cancelled = {false};
        animator.addUpdateListener(anim -> {
            float f = (float) anim.getAnimatedValue();
            view.setTextColor(AppMotionSpecs.lerpSurfaceColor(startColor, targetColor, f));
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled[0] = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (state.animator == animation) {
                    state.animator = null;
                }
                if (!cancelled[0]) {
                    view.setTextColor(targetColor);
                }
            }
        });
        state.animator = animator;
        animator.start();
    }

    private static void animateScale(@NonNull View target,
                                     @NonNull PressState state,
                                     float toScale,
                                     long durationMs,
                                     @NonNull Interpolator interpolator) {
        if (state.animator != null) {
            state.animator.cancel();
            state.animator = null;
        }
        float fromScale = target.getScaleX();
        if (Math.abs(fromScale - toScale) < 0.002f || durationMs <= 0L) {
            target.setScaleX(toScale);
            target.setScaleY(toScale);
            return;
        }
        ValueAnimator animator = ValueAnimator.ofFloat(fromScale, toScale);
        animator.setDuration(durationMs);
        animator.setInterpolator(interpolator);
        final boolean[] cancelled = {false};
        animator.addUpdateListener(anim -> {
            float s = (float) anim.getAnimatedValue();
            target.setScaleX(s);
            target.setScaleY(s);
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled[0] = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (state.animator == animation) {
                    state.animator = null;
                }
                if (!cancelled[0]) {
                    target.setScaleX(toScale);
                    target.setScaleY(toScale);
                }
            }
        });
        state.animator = animator;
        animator.start();
    }

    @NonNull
    private static PressState obtainScaleState(@NonNull View visualTarget) {
        Object existing = visualTarget.getTag(R.id.tag_press_feedback);
        if (existing instanceof PressState state) {
            return state;
        }
        PressState created = new PressState();
        visualTarget.setTag(R.id.tag_press_feedback, created);
        visualTarget.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(@NonNull View v) {
            }

            @Override
            public void onViewDetachedFromWindow(@NonNull View v) {
                if (created.animator != null) {
                    created.animator.cancel();
                    created.animator = null;
                }
                v.setScaleX(1f);
                v.setScaleY(1f);
            }
        });
        return created;
    }

    @NonNull
    private static AlphaState obtainAlphaState(@NonNull View view) {
        Object existing = view.getTag(R.id.tag_alpha_animator);
        if (existing instanceof AlphaState state) {
            return state;
        }
        AlphaState created = new AlphaState();
        view.setTag(R.id.tag_alpha_animator, created);
        view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(@NonNull View v) {
            }

            @Override
            public void onViewDetachedFromWindow(@NonNull View v) {
                if (created.animator != null) {
                    created.animator.cancel();
                    created.animator = null;
                }
            }
        });
        return created;
    }

    @NonNull
    private static TextColorState obtainTextColorState(@NonNull TextView view) {
        Object existing = view.getTag(R.id.tag_text_color_animator);
        if (existing instanceof TextColorState state) {
            return state;
        }
        TextColorState created = new TextColorState();
        view.setTag(R.id.tag_text_color_animator, created);
        view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(@NonNull View v) {
            }

            @Override
            public void onViewDetachedFromWindow(@NonNull View v) {
                if (created.animator != null) {
                    created.animator.cancel();
                    created.animator = null;
                }
            }
        });
        return created;
    }

    @NonNull
    private static ShakeState obtainShakeState(@NonNull View view) {
        Object existing = view.getTag(R.id.tag_shake_animator);
        if (existing instanceof ShakeState state) {
            return state;
        }
        ShakeState created = new ShakeState();
        view.setTag(R.id.tag_shake_animator, created);
        view.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(@NonNull View v) {
            }

            @Override
            public void onViewDetachedFromWindow(@NonNull View v) {
                if (created.animator != null) {
                    created.animator.cancel();
                    created.animator = null;
                }
                v.setTranslationX(0f);
            }
        });
        return created;
    }

    private static final class PressState {
        @Nullable
        ValueAnimator animator;
    }

    private static final class ShakeState {
        @Nullable
        ValueAnimator animator;
    }

    private static final class AlphaState {
        @Nullable
        ValueAnimator animator;
        float targetAlpha;
    }

    private static final class TextColorState {
        @Nullable
        ValueAnimator animator;
        @ColorInt
        int targetColor;
    }
}
