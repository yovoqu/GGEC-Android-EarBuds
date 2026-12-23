package com.ggec.iot.ui.design.motion;

import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.view.View;
import android.view.animation.LinearInterpolator;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

/**
 * 轻量同心雷达波纹扩散视图：用于扫描中、设备连接中、查找响铃等持续感知态。
 *
 * <p>单动画器驱动 3 圈错相圆环，生命周期与窗口附着状态严格绑定：离屏自动停止，回屏按活跃态恢复，
 * 零后台空转；关闭系统动效时自动退化为静态柔和光环。</p>
 */
public final class RadarPulseView extends View {

    private static final int RING_COUNT = 3;
    private static final long CYCLE_MS = 2000L;
    private static final float START_RATIO = 0.34f;
    private static final float MAX_FILL_ALPHA = 0.045f;
    private static final float MAX_STROKE_ALPHA = 0.42f;

    private final Paint fillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint strokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    @ColorInt
    private int color;
    private boolean active;
    private float phase;
    @Nullable
    private ValueAnimator animator;

    public RadarPulseView(@NonNull Context context) {
        super(context);
        fillPaint.setStyle(Paint.Style.FILL);
        strokePaint.setStyle(Paint.Style.STROKE);
        strokePaint.setStrokeWidth(Math.max(1.5f, 1.5f * context.getResources().getDisplayMetrics().density));
        setWillNotDraw(false);
    }

    public void setColor(@ColorInt int color) {
        if (this.color != color) {
            this.color = color;
            invalidate();
        }
    }

    public void setActive(boolean active) {
        if (this.active == active) {
            return;
        }
        this.active = active;
        if (active) {
            startIfReady();
        } else {
            stopAnimator();
            phase = 0f;
            invalidate();
        }
    }

    public boolean isActive() {
        return active;
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (active) {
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
        if (visibility == VISIBLE && active) {
            startIfReady();
        } else if (visibility != VISIBLE) {
            stopAnimator();
        }
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        if (!active || color == 0) {
            return;
        }
        float cx = getWidth() * 0.5f;
        float cy = getHeight() * 0.5f;
        float maxRadius = Math.min(cx, cy) - strokePaint.getStrokeWidth();
        if (maxRadius <= 0f) {
            return;
        }
        if (!ValueAnimator.areAnimatorsEnabled()) {
            drawRing(canvas, cx, cy, maxRadius, 0.35f);
            drawRing(canvas, cx, cy, maxRadius, 0.68f);
            return;
        }
        for (int i = 0; i < RING_COUNT; i++) {
            float progress = (phase + (float) i / RING_COUNT) % 1f;
            drawRing(canvas, cx, cy, maxRadius, progress);
        }
    }

    private void drawRing(@NonNull Canvas canvas,
                          float cx,
                          float cy,
                          float maxRadius,
                          float progress) {
        float radius = maxRadius * (START_RATIO + (1f - START_RATIO) * progress);
        float fade = (float) Math.pow(1f - progress, 1.55);
        int fillAlpha = Math.round(255f * MAX_FILL_ALPHA * fade);
        int strokeAlpha = Math.round(255f * MAX_STROKE_ALPHA * fade);
        if (fillAlpha > 0) {
            fillPaint.setColor(ColorUtils.setAlphaComponent(color, fillAlpha));
            canvas.drawCircle(cx, cy, radius, fillPaint);
        }
        if (strokeAlpha > 0) {
            strokePaint.setColor(ColorUtils.setAlphaComponent(color, strokeAlpha));
            canvas.drawCircle(cx, cy, radius, strokePaint);
        }
    }

    private void startIfReady() {
        if (!isAttachedToWindow() || getVisibility() != VISIBLE) {
            return;
        }
        if (!ValueAnimator.areAnimatorsEnabled()) {
            invalidate();
            return;
        }
        if (animator != null && animator.isRunning()) {
            return;
        }
        ValueAnimator created = ValueAnimator.ofFloat(0f, 1f);
        created.setDuration(CYCLE_MS);
        created.setRepeatCount(ValueAnimator.INFINITE);
        created.setInterpolator(new LinearInterpolator());
        created.addUpdateListener(anim -> {
            phase = (float) anim.getAnimatedValue();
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
