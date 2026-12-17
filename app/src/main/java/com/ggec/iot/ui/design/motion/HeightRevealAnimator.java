package com.ggec.iot.ui.design.motion;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.R;
import com.ggec.iot.ui.design.AppTokens;

/**
 * 可中断的高度展开/收起与边缘裁切动画器。
 *
 * <p>展开前实时按父容器可用宽度测量目标高度；飞行中同步调整 {@code LayoutParams.height}、
 * {@link View#setClipBounds(Rect)}、透明度与轻微垂直位移，结束后自动恢复 {@code WRAP_CONTENT}
 * 并清除裁切矩形，彻底避免折叠动画期间内容溢出或高度锁死问题。</p>
 */
public final class HeightRevealAnimator {

    private static final float SLIDE_OFFSET_DP = 6f;

    private HeightRevealAnimator() {
    }

    public static void setExpanded(@NonNull View view, boolean expanded, boolean animate) {
        setExpanded(view, expanded, animate, AppTokens.DURATION_HEIGHT);
    }

    public static void setExpanded(@NonNull View view,
                                   boolean expanded,
                                   boolean animate,
                                   long durationMs) {
        RevealState state = obtainState(view);

        if (state.animator != null && state.animator.isRunning()) {
            if (state.targetExpanded == expanded) {
                return;
            }
            state.animator.cancel();
            state.animator = null;
        } else {
            boolean currentlyVisible = view.getVisibility() == View.VISIBLE;
            if (currentlyVisible == expanded) {
                if (expanded) {
                    view.setClipBounds(null);
                    view.setAlpha(1f);
                    view.setTranslationY(0f);
                }
                return;
            }
        }

        if (!animate || durationMs <= 0L || !view.isAttachedToWindow()
                || !(view.getParent() instanceof ViewGroup parent) || parent.getWidth() <= 0) {
            snapExpanded(view, state, expanded);
            return;
        }

        int availableWidth = resolveAvailableWidth(parent, view);
        int startHeight;
        int endHeight;
        if (expanded) {
            view.measure(
                    View.MeasureSpec.makeMeasureSpec(availableWidth, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            endHeight = view.getMeasuredHeight();
            if (endHeight <= 0) {
                snapExpanded(view, state, true);
                return;
            }
            startHeight = state.currentHeight >= 0 ? state.currentHeight : 0;
            view.setVisibility(View.VISIBLE);
        } else {
            startHeight = state.currentHeight >= 0 ? state.currentHeight : view.getHeight();
            if (startHeight <= 0) {
                snapExpanded(view, state, false);
                return;
            }
            endHeight = 0;
        }

        ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (lp == null) {
            snapExpanded(view, state, expanded);
            return;
        }

        float slidePx = SLIDE_OFFSET_DP * view.getResources().getDisplayMetrics().density;
        state.targetExpanded = expanded;
        state.currentHeight = startHeight;

        lp.height = startHeight;
        view.setLayoutParams(lp);
        int initClipW = Math.max(1, view.getWidth() > 0 ? view.getWidth() : availableWidth);
        view.setClipBounds(new Rect(0, 0, initClipW, Math.max(0, startHeight)));

        ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(durationMs);
        animator.setInterpolator(expanded
                ? AppMotionSpecs.Curves.EMPHASIZED_DECELERATE
                : AppMotionSpecs.Curves.EMPHASIZED_ACCELERATE);
        final boolean[] cancelled = {false};

        animator.addUpdateListener(anim -> {
            float f = (float) anim.getAnimatedValue();
            int h = AppMotionSpecs.lerpInt(startHeight, endHeight, f);
            state.currentHeight = h;

            ViewGroup.LayoutParams curLp = view.getLayoutParams();
            if (curLp != null && curLp.height != h) {
                curLp.height = h;
                view.setLayoutParams(curLp);
            }
            int clipW = Math.max(1, view.getWidth() > 0 ? view.getWidth() : availableWidth);
            view.setClipBounds(new Rect(0, 0, clipW, Math.max(0, h)));

            if (expanded) {
                view.setAlpha(AppMotionSpecs.clamp01(f / 0.7f));
                view.setTranslationY(AppMotionSpecs.lerp(-slidePx, 0f, f));
            } else {
                view.setAlpha(1f - AppMotionSpecs.clamp01(f / 0.75f));
                view.setTranslationY(AppMotionSpecs.lerp(0f, -slidePx * 0.5f, f));
            }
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
                if (cancelled[0]) {
                    return;
                }
                snapExpanded(view, state, expanded);
            }
        });

        state.animator = animator;
        animator.start();
    }

    /** 在两种非零高度之间连续平滑过渡。 */
    public static void animateHeightTo(@NonNull View view,
                                       int targetHeightPx,
                                       long durationMs,
                                       boolean restoreWrapOnEnd) {
        RevealState state = obtainState(view);
        if (state.animator != null) {
            state.animator.cancel();
            state.animator = null;
        }
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (lp == null) {
            return;
        }
        int startHeight = state.currentHeight >= 0 ? state.currentHeight : view.getHeight();
        if (!view.isAttachedToWindow() || !view.isLaidOut() || durationMs <= 0L || startHeight <= 0
                || startHeight == targetHeightPx) {
            lp.height = restoreWrapOnEnd ? ViewGroup.LayoutParams.WRAP_CONTENT : targetHeightPx;
            view.setLayoutParams(lp);
            state.currentHeight = -1;
            return;
        }
        state.currentHeight = startHeight;
        ValueAnimator animator = ValueAnimator.ofInt(startHeight, targetHeightPx);
        animator.setDuration(durationMs);
        animator.setInterpolator(AppMotionSpecs.Curves.STANDARD);
        final boolean[] cancelled = {false};
        animator.addUpdateListener(anim -> {
            int h = (int) anim.getAnimatedValue();
            state.currentHeight = h;
            ViewGroup.LayoutParams curLp = view.getLayoutParams();
            if (curLp != null && curLp.height != h) {
                curLp.height = h;
                view.setLayoutParams(curLp);
            }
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
                state.currentHeight = -1;
                if (!cancelled[0]) {
                    ViewGroup.LayoutParams curLp = view.getLayoutParams();
                    if (curLp != null) {
                        curLp.height = restoreWrapOnEnd
                                ? ViewGroup.LayoutParams.WRAP_CONTENT : targetHeightPx;
                        view.setLayoutParams(curLp);
                    }
                }
            }
        });
        state.animator = animator;
        animator.start();
    }

    private static void snapExpanded(@NonNull View view,
                                     @NonNull RevealState state,
                                     boolean expanded) {
        state.currentHeight = -1;
        state.targetExpanded = expanded;
        view.setClipBounds(null);
        view.setAlpha(1f);
        view.setTranslationY(0f);
        ViewGroup.LayoutParams lp = view.getLayoutParams();
        if (lp != null && lp.height != ViewGroup.LayoutParams.WRAP_CONTENT) {
            lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
            view.setLayoutParams(lp);
        }
        view.setVisibility(expanded ? View.VISIBLE : View.GONE);
    }

    private static int resolveAvailableWidth(@NonNull ViewGroup parent, @NonNull View child) {
        int width = parent.getWidth() - parent.getPaddingLeft() - parent.getPaddingRight();
        if (child.getLayoutParams() instanceof ViewGroup.MarginLayoutParams mlp) {
            width -= (mlp.leftMargin + mlp.rightMargin);
        }
        return Math.max(1, width);
    }

    @NonNull
    private static RevealState obtainState(@NonNull View view) {
        Object existing = view.getTag(R.id.tag_height_reveal_animator);
        if (existing instanceof RevealState state) {
            return state;
        }
        RevealState created = new RevealState();
        view.setTag(R.id.tag_height_reveal_animator, created);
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
                created.currentHeight = -1;
                v.setClipBounds(null);
                v.setAlpha(1f);
                v.setTranslationY(0f);
                ViewGroup.LayoutParams lp = v.getLayoutParams();
                if (lp != null && lp.height >= 0 && created.targetExpanded) {
                    lp.height = ViewGroup.LayoutParams.WRAP_CONTENT;
                }
            }
        });
        return created;
    }

    private static final class RevealState {
        @Nullable
        ValueAnimator animator;
        int currentHeight = -1;
        boolean targetExpanded;
    }
}
