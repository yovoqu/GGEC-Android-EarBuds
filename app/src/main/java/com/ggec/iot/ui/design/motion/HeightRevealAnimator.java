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
 * 上下外边距、{@link View#setClipBounds(Rect)}、透明度与轻微垂直位移，结束后自动恢复原始高度与外边距
 * 并清除裁切矩形，彻底避免折叠动画期间内容溢出、留白跳变或高度锁死问题。</p>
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
        ViewGroup.LayoutParams lp = view.getLayoutParams();

        if (!animate || durationMs <= 0L) {
            if (state.animator != null) {
                state.animator.cancel();
                state.animator = null;
            }
            captureLayoutBaseline(lp, state);
            snapExpanded(view, state, expanded);
            return;
        }

        boolean wasRunning = state.animator != null && state.animator.isRunning();
        if (wasRunning) {
            if (state.targetExpanded == expanded) {
                return;
            }
            state.animator.cancel();
            state.animator = null;
        } else {
            if (state.animator != null) {
                state.animator.cancel();
                state.animator = null;
            }
            boolean currentlyVisible = view.getVisibility() == View.VISIBLE;
            if (currentlyVisible == expanded) {
                captureLayoutBaseline(lp, state);
                snapExpanded(view, state, expanded);
                return;
            }
        }

        captureLayoutBaseline(lp, state);

        if (!view.isAttachedToWindow()
                || !(view.getParent() instanceof ViewGroup parent) || parent.getWidth() <= 0
                || lp == null) {
            snapExpanded(view, state, expanded);
            return;
        }

        int availableWidth = resolveAvailableWidth(parent, view);
        int widthSpec = resolveWidthMeasureSpec(lp, availableWidth);
        int startHeight;
        int endHeight;
        if (expanded) {
            view.measure(widthSpec,
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            endHeight = state.savedLayoutHeight > 0
                    ? state.savedLayoutHeight
                    : view.getMeasuredHeight();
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

        float slidePx = SLIDE_OFFSET_DP * view.getResources().getDisplayMetrics().density;
        float startAlpha = wasRunning ? view.getAlpha() : (expanded ? 0f : 1f);
        float targetAlpha = expanded ? 1f : 0f;
        float startTransY = wasRunning ? view.getTranslationY() : (expanded ? -slidePx : 0f);
        float targetTransY = expanded ? 0f : -slidePx * 0.5f;

        int startTopMargin = 0;
        int targetTopMargin = 0;
        int startBottomMargin = 0;
        int targetBottomMargin = 0;
        if (lp instanceof ViewGroup.MarginLayoutParams mlp) {
            startTopMargin = wasRunning ? mlp.topMargin : (expanded ? 0 : state.savedTopMargin);
            targetTopMargin = expanded ? state.savedTopMargin : 0;
            startBottomMargin = wasRunning
                    ? mlp.bottomMargin
                    : (expanded ? 0 : state.savedBottomMargin);
            targetBottomMargin = expanded ? state.savedBottomMargin : 0;
            mlp.topMargin = startTopMargin;
            mlp.bottomMargin = startBottomMargin;
        }

        state.targetExpanded = expanded;
        state.currentHeight = startHeight;

        lp.height = startHeight;
        view.setLayoutParams(lp);
        view.setAlpha(startAlpha);
        view.setTranslationY(startTransY);
        int initClipW = Math.max(1, view.getWidth() > 0 ? view.getWidth() : availableWidth);
        view.setClipBounds(new Rect(0, 0, initClipW, Math.max(0, startHeight)));

        ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(durationMs);
        animator.setInterpolator(expanded
                ? AppMotionSpecs.Curves.EMPHASIZED_DECELERATE
                : AppMotionSpecs.Curves.EMPHASIZED_ACCELERATE);
        final boolean[] cancelled = {false};

        final int sTop = startTopMargin;
        final int eTop = targetTopMargin;
        final int sBottom = startBottomMargin;
        final int eBottom = targetBottomMargin;

        animator.addUpdateListener(anim -> {
            float f = (float) anim.getAnimatedValue();
            int h = AppMotionSpecs.lerpInt(startHeight, endHeight, f);
            state.currentHeight = h;

            ViewGroup.LayoutParams curLp = view.getLayoutParams();
            if (curLp != null) {
                boolean changed = false;
                if (curLp.height != h) {
                    curLp.height = h;
                    changed = true;
                }
                if (curLp instanceof ViewGroup.MarginLayoutParams mlp) {
                    int nextTop = AppMotionSpecs.lerpInt(sTop, eTop, f);
                    int nextBottom = AppMotionSpecs.lerpInt(sBottom, eBottom, f);
                    if (mlp.topMargin != nextTop || mlp.bottomMargin != nextBottom) {
                        mlp.topMargin = nextTop;
                        mlp.bottomMargin = nextBottom;
                        changed = true;
                    }
                }
                if (changed) {
                    view.setLayoutParams(curLp);
                }
            }
            int clipW = Math.max(1, view.getWidth() > 0 ? view.getWidth() : availableWidth);
            view.setClipBounds(new Rect(0, 0, clipW, Math.max(0, h)));

            float alphaProgress = expanded
                    ? AppMotionSpecs.clamp01(f / 0.7f)
                    : AppMotionSpecs.clamp01(f / 0.75f);
            view.setAlpha(AppMotionSpecs.lerp(startAlpha, targetAlpha, alphaProgress));
            view.setTranslationY(AppMotionSpecs.lerp(startTransY, targetTransY, f));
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

    private static void captureLayoutBaseline(@Nullable ViewGroup.LayoutParams lp,
                                              @NonNull RevealState state) {
        if (lp == null) {
            return;
        }
        if (!state.heightCaptured) {
            state.heightCaptured = true;
            state.savedLayoutHeight = lp.height > 0
                    ? lp.height
                    : ViewGroup.LayoutParams.WRAP_CONTENT;
        }
        if (!state.marginsCaptured && lp instanceof ViewGroup.MarginLayoutParams mlp) {
            state.marginsCaptured = true;
            state.savedTopMargin = mlp.topMargin;
            state.savedBottomMargin = mlp.bottomMargin;
        }
    }

    private static int resolveWidthMeasureSpec(@NonNull ViewGroup.LayoutParams lp,
                                               int availableWidth) {
        if (lp.width == ViewGroup.LayoutParams.WRAP_CONTENT) {
            return View.MeasureSpec.makeMeasureSpec(availableWidth, View.MeasureSpec.AT_MOST);
        }
        if (lp.width > 0) {
            return View.MeasureSpec.makeMeasureSpec(lp.width, View.MeasureSpec.EXACTLY);
        }
        return View.MeasureSpec.makeMeasureSpec(availableWidth, View.MeasureSpec.EXACTLY);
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
        if (lp != null) {
            boolean changed = false;
            int restoreHeight = state.heightCaptured
                    ? state.savedLayoutHeight
                    : ViewGroup.LayoutParams.WRAP_CONTENT;
            if (lp.height != restoreHeight) {
                lp.height = restoreHeight;
                changed = true;
            }
            if (state.marginsCaptured && lp instanceof ViewGroup.MarginLayoutParams mlp
                    && (mlp.topMargin != state.savedTopMargin
                    || mlp.bottomMargin != state.savedBottomMargin)) {
                mlp.topMargin = state.savedTopMargin;
                mlp.bottomMargin = state.savedBottomMargin;
                changed = true;
            }
            if (changed) {
                view.setLayoutParams(lp);
            }
        }
        int targetVisibility = expanded ? View.VISIBLE : View.GONE;
        if (view.getVisibility() != targetVisibility) {
            view.setVisibility(targetVisibility);
        }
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
                snapExpanded(v, created, created.targetExpanded);
            }
        });
        return created;
    }

    private static final class RevealState {
        @Nullable
        ValueAnimator animator;
        int currentHeight = -1;
        boolean targetExpanded;
        boolean heightCaptured;
        int savedLayoutHeight = ViewGroup.LayoutParams.WRAP_CONTENT;
        boolean marginsCaptured;
        int savedTopMargin;
        int savedBottomMargin;
    }
}
