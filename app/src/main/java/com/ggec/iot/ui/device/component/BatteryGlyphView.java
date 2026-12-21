package com.ggec.iot.ui.device.component;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotionSpecs;

/**
 * 电量电池图形（公共组件层）：外框 + 右侧电芯帽 + 按电量平滑插值填充的内条。
 *
 * <p>纯绘制原语，不持有业务：未知电量传 {@code level < 0}，只画空心外框、不填充；
 * 同一组件实例在电量或告警色变化时平滑过渡填充条长度与色调。</p>
 */
public final class BatteryGlyphView extends View {

    private final Paint outline = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF body = new RectF();
    private final RectF cap = new RectF();
    private final RectF inner = new RectF();
    private final float density;

    private int level = -1;
    private float displayedRatio = -1f;
    @ColorInt
    private int displayedTint;
    @ColorInt
    private int targetTint;
    private boolean initialized;
    @Nullable
    private ValueAnimator animator;

    public BatteryGlyphView(@NonNull Context context) {
        super(context);
        density = context.getResources().getDisplayMetrics().density;
        outline.setStyle(Paint.Style.STROKE);
        outline.setStrokeWidth(dp(1.0f));
        outline.setStrokeCap(Paint.Cap.ROUND);
        outline.setStrokeJoin(Paint.Join.ROUND);
        fill.setStyle(Paint.Style.FILL);
    }

    public void setState(int level, boolean charging, @ColorInt int tint) {
        float targetRatio = level < 0 ? -1f : Math.max(0, Math.min(100, level)) / 100f;
        if (initialized && this.level == level && this.targetTint == tint) {
            return;
        }
        this.level = level;
        this.targetTint = tint;
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
        if (!initialized || !isAttachedToWindow() || !isLaidOut() || targetRatio < 0f) {
            initialized = true;
            displayedRatio = targetRatio;
            displayedTint = tint;
            applyPaints(targetRatio < 0f, tint);
            invalidate();
            return;
        }

        float startRatio = displayedRatio < 0f ? 0f : displayedRatio;
        int startTint = displayedTint;
        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(AppTokens.DURATION_NORMAL);
        anim.setInterpolator(AppMotionSpecs.Curves.EMPHASIZED_DECELERATE);
        final boolean[] cancelled = {false};
        anim.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            displayedRatio = AppMotionSpecs.lerp(startRatio, targetRatio, f);
            displayedTint = AppMotionSpecs.lerpColor(startTint, tint, f);
            applyPaints(false, displayedTint);
            invalidate();
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled[0] = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (animator == animation) {
                    animator = null;
                }
                if (!cancelled[0]) {
                    displayedRatio = targetRatio;
                    displayedTint = tint;
                    applyPaints(false, tint);
                    invalidate();
                }
            }
        });
        animator = anim;
        anim.start();
    }

    @Override
    protected void onDetachedFromWindow() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
        super.onDetachedFromWindow();
    }

    private void applyPaints(boolean unknown, @ColorInt int tint) {
        outline.setColor(withAlpha(tint, unknown ? 0x5A : 0xB8));
        fill.setColor(tint);
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        float w = getWidth();
        float h = getHeight();
        float pad = dp(0.7f);
        float capW = dp(2.0f);
        float capGap = dp(1.4f);
        float bodyRight = w - pad - capGap - capW;

        body.set(pad, pad, bodyRight, h - pad);
        float radius = Math.min(body.height() * 0.26f, dp(3.4f));
        canvas.drawRoundRect(body, radius, radius, outline);

        cap.set(bodyRight + capGap, h * 0.5f - h * 0.18f, w - pad, h * 0.5f + h * 0.18f);
        float capRadius = capW * 0.5f;
        canvas.drawRoundRect(cap, capRadius, capRadius, outline);

        if (displayedRatio < 0f) {
            return;
        }
        float innerPad = dp(2.1f);
        float available = body.width() - innerPad * 2f;
        if (available <= 0f) {
            return;
        }
        float fillWidth = Math.max(dp(1.6f), available * AppMotionSpecs.clamp01(displayedRatio));
        inner.set(body.left + innerPad, body.top + innerPad,
                body.left + innerPad + Math.min(fillWidth, available), body.bottom - innerPad);
        float innerRadius = Math.min((body.height() - innerPad * 2f) * 0.3f, fillWidth * 0.45f);
        canvas.drawRoundRect(inner, innerRadius, innerRadius, fill);
    }

    private float dp(float value) {
        return value * density;
    }

    @ColorInt
    private static int withAlpha(@ColorInt int color, int alpha) {
        return (color & 0x00FFFFFF) | (alpha << 24);
    }
}
