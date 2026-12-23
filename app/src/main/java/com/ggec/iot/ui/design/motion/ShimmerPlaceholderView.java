package com.ggec.iot.ui.design.motion;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.view.View;
import android.view.animation.LinearInterpolator;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

/**
 * 轻量骨架扫光占位视图：用于连接中/同步中功能卡或列表项的柔和加载感知。
 *
 * <p>通过单次 {@link LinearGradient} + {@link Matrix} 平移绘制高光带，避免每帧新建对象；
 * 不可见或离屏时自动停止动画，关闭系统动效时退化为静态圆角占位块。</p>
 */
public final class ShimmerPlaceholderView extends View {

    private static final long SHIMMER_DURATION_MS = 1350L;

    private final Paint basePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint shimmerPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bounds = new RectF();
    private final Matrix shaderMatrix = new Matrix();

    private float cornerRadiusPx;
    @ColorInt
    private int baseColor;
    @ColorInt
    private int highlightColor;
    private boolean shimmerActive = true;
    private float progress;
    @Nullable
    private LinearGradient shimmerShader;
    @Nullable
    private ValueAnimator animator;

    public ShimmerPlaceholderView(@NonNull Context context) {
        super(context);
        setWillNotDraw(false);
    }

    public void setStyle(@ColorInt int baseColor, @ColorInt int highlightColor, float cornerRadiusDp) {
        this.baseColor = baseColor;
        this.highlightColor = highlightColor;
        this.cornerRadiusPx = cornerRadiusDp * getResources().getDisplayMetrics().density;
        basePaint.setColor(baseColor);
        rebuildShader(getWidth());
        invalidate();
    }

    public void setShimmerActive(boolean active) {
        if (this.shimmerActive == active) {
            return;
        }
        this.shimmerActive = active;
        if (active) {
            startIfReady();
        } else {
            stopAnimator();
            invalidate();
        }
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        bounds.set(0f, 0f, w, h);
        rebuildShader(w);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (shimmerActive) {
            startIfReady();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        stopAnimator();
        super.onDetachedFromWindow();
    }

    @Override
    protected void onVisibilityChanged(@NonNull View changedView, int visibility) {
        super.onVisibilityChanged(changedView, visibility);
        if (visibility == VISIBLE && shimmerActive) {
            startIfReady();
        } else if (visibility != VISIBLE) {
            stopAnimator();
        }
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        if (bounds.width() <= 0f || bounds.height() <= 0f) {
            return;
        }
        canvas.drawRoundRect(bounds, cornerRadiusPx, cornerRadiusPx, basePaint);
        if (!shimmerActive || shimmerShader == null || !ValueAnimator.areAnimatorsEnabled()) {
            return;
        }
        float w = bounds.width();
        float dx = -w + (2f * w) * progress;
        shaderMatrix.setTranslate(dx, 0f);
        shimmerShader.setLocalMatrix(shaderMatrix);
        canvas.drawRoundRect(bounds, cornerRadiusPx, cornerRadiusPx, shimmerPaint);
    }

    private void rebuildShader(int width) {
        if (width <= 0 || highlightColor == 0) {
            shimmerShader = null;
            return;
        }
        int transparent = highlightColor & 0x00FFFFFF;
        shimmerShader = new LinearGradient(
                0f, 0f, width * 0.75f, 0f,
                new int[]{transparent, highlightColor, transparent},
                new float[]{0f, 0.5f, 1f},
                Shader.TileMode.CLAMP);
        shimmerPaint.setShader(shimmerShader);
    }

    private void startIfReady() {
        if (!isAttachedToWindow() || getVisibility() != VISIBLE || !ValueAnimator.areAnimatorsEnabled()) {
            return;
        }
        if (animator != null && animator.isRunning()) {
            return;
        }
        ValueAnimator created = ValueAnimator.ofFloat(0f, 1f);
        created.setDuration(SHIMMER_DURATION_MS);
        created.setRepeatCount(ValueAnimator.INFINITE);
        created.setInterpolator(new LinearInterpolator());
        created.addUpdateListener(anim -> {
            progress = (float) anim.getAnimatedValue();
            invalidate();
        });
        animator = created;
        created.start();
    }

    private void stopAnimator() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
    }
}
