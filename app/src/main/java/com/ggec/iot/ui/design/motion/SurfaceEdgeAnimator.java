package com.ggec.iot.ui.design.motion;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.View;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.R;
import com.ggec.iot.ui.design.AppTokens;

/**
 * 组件边缘形态可中断连续变形器。
 *
 * <p>在同一 {@link GradientDrawable}（含被 {@link RippleDrawable} 包装的第 0 层背景）上连续插值
 * 填充色、描边色、描边宽度、圆角半径、{@code elevation} 与阴影颜色；若动画飞行中状态再次变化，
 * 直接从当前帧快照无缝重定向至新目标，不重建 Drawable。</p>
 */
public final class SurfaceEdgeAnimator {

    private SurfaceEdgeAnimator() {
    }

    public static void apply(@NonNull View target,
                             @NonNull SurfaceEdgeSpec spec,
                             boolean animate) {
        apply(target, spec, animate, AppTokens.DURATION_EDGE);
    }

    public static void apply(@NonNull View target,
                             @NonNull SurfaceEdgeSpec spec,
                             boolean animate,
                             long durationMs) {
        EdgeState state = obtainState(target);
        GradientDrawable drawable = ensureGradientDrawable(target, spec);

        if (state.animator != null && state.animator.isRunning() && spec.equals(state.target)) {
            return;
        }
        if (state.animator == null && spec.equals(state.current)) {
            return;
        }
        if (state.animator != null) {
            state.animator.cancel();
            state.animator = null;
        }

        SurfaceEdgeSpec from = state.current;
        if (!animate || from == null || !target.isAttachedToWindow() || !target.isLaidOut()
                || durationMs <= 0L) {
            applySnapshot(target, drawable, spec, state);
            state.current = spec;
            state.target = null;
            return;
        }

        int startSpot = from.spotShadowColor() != 0
                ? from.spotShadowColor()
                : state.defaultSpotShadowColor;
        int endSpot = spec.spotShadowColor() != 0
                ? spec.spotShadowColor()
                : state.defaultSpotShadowColor;
        int startAmbient = from.ambientShadowColor() != 0
                ? from.ambientShadowColor()
                : state.defaultAmbientShadowColor;
        int endAmbient = spec.ambientShadowColor() != 0
                ? spec.ambientShadowColor()
                : state.defaultAmbientShadowColor;
        boolean animateSpot = spec.spotShadowColor() != 0 || from.spotShadowColor() != 0;
        boolean animateAmbient = spec.ambientShadowColor() != 0 || from.ambientShadowColor() != 0;

        state.target = spec;
        ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(durationMs);
        animator.setInterpolator(AppMotionSpecs.Curves.STANDARD);
        final boolean[] cancelled = {false};
        animator.addUpdateListener(anim -> {
            float f = (float) anim.getAnimatedValue();
            int fill = AppMotionSpecs.lerpSurfaceColor(from.fillColor(), spec.fillColor(), f);
            int stroke = AppMotionSpecs.lerpSurfaceColor(from.strokeColor(), spec.strokeColor(), f);
            float strokeW = AppMotionSpecs.lerp(from.strokeWidthPx(), spec.strokeWidthPx(), f);
            float radius = AppMotionSpecs.lerp(from.cornerRadiusPx(), spec.cornerRadiusPx(), f);
            float elevation = AppMotionSpecs.lerp(from.elevationPx(), spec.elevationPx(), f);
            int spot = animateSpot ? AppMotionSpecs.lerpSurfaceColor(startSpot, endSpot, f) : 0;
            int ambient = animateAmbient
                    ? AppMotionSpecs.lerpSurfaceColor(startAmbient, endAmbient, f) : 0;

            SurfaceEdgeSpec frame = spec.oval()
                    ? SurfaceEdgeSpec.oval(fill, stroke, strokeW, elevation).withShadows(spot, ambient)
                    : SurfaceEdgeSpec.rounded(fill, stroke, strokeW, radius, elevation)
                            .withShadows(spot, ambient);
            applySnapshot(target, drawable, frame, state);
            state.current = frame;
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
                    state.target = null;
                }
                if (!cancelled[0]) {
                    applySnapshot(target, drawable, spec, state);
                    state.current = spec;
                }
            }
        });
        state.animator = animator;
        animator.start();
    }

    /**
     * 在双色渐变 {@link GradientDrawable} 上平滑过渡起止颜色（用于主操作渐变胶囊/声场按钮等）。
     */
    public static void animateGradientColors(@NonNull View target,
                                             @NonNull GradientDrawable drawable,
                                             @ColorInt int startFrom,
                                             @ColorInt int startTo,
                                             @ColorInt int endFrom,
                                             @ColorInt int endTo,
                                             long durationMs) {
        EdgeState state = obtainState(target);
        if (state.gradientAnimator != null && state.gradientAnimator.isRunning()
                && state.targetGradStart == startTo && state.targetGradEnd == endTo) {
            return;
        }
        if (state.gradientAnimator == null && state.gradientSet
                && state.lastGradStart == startTo && state.lastGradEnd == endTo) {
            return;
        }
        if (state.gradientAnimator != null) {
            state.gradientAnimator.cancel();
            state.gradientAnimator = null;
        }
        int curStart = state.gradientSet ? state.lastGradStart : startFrom;
        int curEnd = state.gradientSet ? state.lastGradEnd : endFrom;
        if (!target.isAttachedToWindow() || !target.isLaidOut() || durationMs <= 0L) {
            drawable.setColors(new int[]{startTo, endTo});
            state.lastGradStart = startTo;
            state.lastGradEnd = endTo;
            state.targetGradStart = startTo;
            state.targetGradEnd = endTo;
            state.gradientSet = true;
            return;
        }
        state.targetGradStart = startTo;
        state.targetGradEnd = endTo;
        ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(durationMs);
        animator.setInterpolator(AppMotionSpecs.Curves.STANDARD);
        final boolean[] cancelled = {false};
        animator.addUpdateListener(anim -> {
            float f = (float) anim.getAnimatedValue();
            int s = AppMotionSpecs.lerpSurfaceColor(curStart, startTo, f);
            int e = AppMotionSpecs.lerpSurfaceColor(curEnd, endTo, f);
            state.lastGradStart = s;
            state.lastGradEnd = e;
            state.gradientSet = true;
            drawable.setColors(new int[]{s, e});
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled[0] = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (state.gradientAnimator == animation) {
                    state.gradientAnimator = null;
                }
                if (!cancelled[0]) {
                    state.lastGradStart = startTo;
                    state.lastGradEnd = endTo;
                    state.gradientSet = true;
                    drawable.setColors(new int[]{startTo, endTo});
                }
            }
        });
        state.gradientAnimator = animator;
        animator.start();
    }

    private static void applySnapshot(@NonNull View target,
                                      @NonNull GradientDrawable drawable,
                                      @NonNull SurfaceEdgeSpec spec,
                                      @NonNull EdgeState state) {
        drawable.setShape(spec.oval() ? GradientDrawable.OVAL : GradientDrawable.RECTANGLE);
        drawable.setColor(spec.fillColor());
        if (!spec.oval()) {
            drawable.setCornerRadius(spec.cornerRadiusPx());
        }
        if (spec.strokeWidthPx() > 0.05f && Color.alpha(spec.strokeColor()) > 0) {
            drawable.setStroke(Math.max(1, Math.round(spec.strokeWidthPx())), spec.strokeColor());
        } else {
            drawable.setStroke(0, Color.TRANSPARENT);
        }
        target.setElevation(spec.elevationPx());
        if (spec.spotShadowColor() != 0) {
            target.setOutlineSpotShadowColor(spec.spotShadowColor());
        } else if (state.defaultsCaptured) {
            target.setOutlineSpotShadowColor(state.defaultSpotShadowColor);
        }
        if (spec.ambientShadowColor() != 0) {
            target.setOutlineAmbientShadowColor(spec.ambientShadowColor());
        } else if (state.defaultsCaptured) {
            target.setOutlineAmbientShadowColor(state.defaultAmbientShadowColor);
        }
    }

    @NonNull
    private static GradientDrawable ensureGradientDrawable(@NonNull View target,
                                                           @NonNull SurfaceEdgeSpec spec) {
        Drawable bg = target.getBackground();
        if (bg instanceof RippleDrawable ripple && ripple.getNumberOfLayers() > 0) {
            Drawable content = ripple.getDrawable(0);
            if (content instanceof GradientDrawable gd) {
                Drawable mutated = gd.mutate();
                if (mutated instanceof GradientDrawable mgd) {
                    return mgd;
                }
            }
        }
        if (bg instanceof GradientDrawable gd) {
            Drawable mutated = gd.mutate();
            if (mutated instanceof GradientDrawable mgd) {
                return mgd;
            }
        }
        GradientDrawable created = new GradientDrawable();
        created.setShape(spec.oval() ? GradientDrawable.OVAL : GradientDrawable.RECTANGLE);
        target.setBackground(created);
        return created;
    }

    @NonNull
    private static EdgeState obtainState(@NonNull View target) {
        Object existing = target.getTag(R.id.tag_surface_edge_animator);
        if (existing instanceof EdgeState state) {
            return state;
        }
        EdgeState created = new EdgeState();
        created.defaultSpotShadowColor = target.getOutlineSpotShadowColor();
        created.defaultAmbientShadowColor = target.getOutlineAmbientShadowColor();
        created.defaultsCaptured = true;
        target.setTag(R.id.tag_surface_edge_animator, created);
        target.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(@NonNull View v) {
            }

            @Override
            public void onViewDetachedFromWindow(@NonNull View v) {
                if (created.animator != null) {
                    created.animator.cancel();
                    created.animator = null;
                }
                if (created.gradientAnimator != null) {
                    created.gradientAnimator.cancel();
                    created.gradientAnimator = null;
                }
                created.target = null;
            }
        });
        return created;
    }

    private static final class EdgeState {
        @Nullable
        SurfaceEdgeSpec current;
        @Nullable
        SurfaceEdgeSpec target;
        @Nullable
        ValueAnimator animator;
        @Nullable
        ValueAnimator gradientAnimator;
        boolean gradientSet;
        @ColorInt
        int lastGradStart;
        @ColorInt
        int lastGradEnd;
        @ColorInt
        int targetGradStart;
        @ColorInt
        int targetGradEnd;
        boolean defaultsCaptured;
        int defaultSpotShadowColor;
        int defaultAmbientShadowColor;
    }
}
