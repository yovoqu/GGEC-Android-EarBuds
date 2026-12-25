package com.ggec.iot.ui.ai.orb;

import android.animation.ArgbEvaluator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.SweepGradient;
import android.view.View;
import android.view.animation.LinearInterpolator;

import androidx.annotation.NonNull;
import androidx.core.graphics.ColorUtils;

/**
 * 原创 AI 伴侣形象「灵眸 / Lumina」9 态矢量渲染视图：
 * <ul>
 *   <li>外层状态光环：随 {@link OrbVisualState} 切换彗星旋转、极光呼吸、声波涟漪、双星公转、静止灰环与警示脉冲；</li>
 *   <li>核心琉璃珠体：多段径向渐变 + 左上角月牙高光；</li>
 *   <li>灵动双眸：9 种状态独立眼眸形态 + 自然眨眼与微扫视，所有色彩与音频电平逐帧平滑插值；</li>
 *   <li>微标：右上角视觉感知青绿点、右下角静音斜杠微标。</li>
 * </ul>
 */
public final class AiAvatarOrbView extends View {

    private static final float TOTAL_SIZE_DP = 68f;
    private static final float CORE_RADIUS_DP = 24f;

    private final float density;
    private final ArgbEvaluator argbEvaluator = new ArgbEvaluator();
    private final Paint auraPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint ringPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint corePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint highlightPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint eyePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint slashPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF arcRect = new RectF();
    private final RectF eyeRect = new RectF();
    private final Path eyePath = new Path();

    private final ValueAnimator ticker;
    private OrbVisualState state = OrbVisualState.HIDDEN;
    private boolean hasVideo;
    private float targetAudioLevel;
    private float smoothAudioLevel;
    private float phase;
    private long lastTickMs;

    private int currentPrimary = 0xFF2B6BFF;
    private int currentSecondary = 0xFF00D4FF;
    private int targetPrimary = 0xFF2B6BFF;
    private int targetSecondary = 0xFF00D4FF;

    public AiAvatarOrbView(@NonNull Context context) {
        super(context);
        this.density = context.getResources().getDisplayMetrics().density;

        ringPaint.setStyle(Paint.Style.STROKE);
        ringPaint.setStrokeCap(Paint.Cap.ROUND);
        highlightPaint.setStyle(Paint.Style.FILL);
        eyePaint.setStyle(Paint.Style.FILL);
        eyePaint.setStrokeCap(Paint.Cap.ROUND);
        eyePaint.setColor(0xFFF6FAFF);
        badgePaint.setStyle(Paint.Style.FILL);
        slashPaint.setStyle(Paint.Style.STROKE);
        slashPaint.setStrokeCap(Paint.Cap.ROUND);
        slashPaint.setColor(0xFFFFFFFF);

        ticker = ValueAnimator.ofFloat(0f, 1f);
        ticker.setDuration(10_000L);
        ticker.setRepeatCount(ValueAnimator.INFINITE);
        ticker.setInterpolator(new LinearInterpolator());
        ticker.addUpdateListener(anim -> onFrameTick());
    }

    public void setOrbState(@NonNull OrbVisualState nextState, boolean hasVideo, float audioLevel) {
        this.state = nextState;
        this.hasVideo = hasVideo;
        this.targetAudioLevel = Math.max(0f, Math.min(1f, audioLevel));
        applyTargetPalette(nextState);
        if (nextState == OrbVisualState.HIDDEN) {
            stopTicker();
        } else if (isAttachedToWindow()) {
            startTicker();
        }
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int size = Math.round(TOTAL_SIZE_DP * density);
        setMeasuredDimension(size, size);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (state != OrbVisualState.HIDDEN) {
            startTicker();
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        stopTicker();
        super.onDetachedFromWindow();
    }

    private void startTicker() {
        if (!ticker.isRunning()) {
            lastTickMs = System.nanoTime() / 1_000_000L;
            ticker.start();
        }
    }

    private void stopTicker() {
        if (ticker.isRunning()) {
            ticker.cancel();
        }
    }

    private void onFrameTick() {
        long now = System.nanoTime() / 1_000_000L;
        float dt = Math.min(0.05f, Math.max(0.004f, (now - lastTickMs) / 1000f));
        lastTickMs = now;
        phase += dt;

        float colorLerp = Math.min(1f, dt * 7f);
        currentPrimary = (int) argbEvaluator.evaluate(colorLerp, currentPrimary, targetPrimary);
        currentSecondary = (int) argbEvaluator.evaluate(colorLerp, currentSecondary, targetSecondary);
        smoothAudioLevel += (targetAudioLevel - smoothAudioLevel) * Math.min(1f, dt * 12f);
        invalidate();
    }

    private void applyTargetPalette(@NonNull OrbVisualState s) {
        switch (s) {
            case CONNECTING -> {
                targetPrimary = 0xFF3E68FF;
                targetSecondary = 0xFF7B9CFF;
            }
            case AMBIENT_OBSERVING -> {
                targetPrimary = 0xFF0E7C94;
                targetSecondary = 0xFF2FE6C8;
            }
            case AMBIENT_IDLE -> {
                targetPrimary = 0xFF283A8A;
                targetSecondary = 0xFF5D7DF2;
            }
            case LISTENING_ACTIVE -> {
                targetPrimary = 0xFF1D62FF;
                targetSecondary = 0xFF38D9FF;
            }
            case THINKING -> {
                targetPrimary = 0xFF5E3AF2;
                targetSecondary = 0xFFA678FF;
            }
            case SPEAKING -> {
                targetPrimary = 0xFF2272FF;
                targetSecondary = 0xFF42F5D7;
            }
            case MUTED -> {
                targetPrimary = 0xFF4B5568;
                targetSecondary = 0xFF8893A6;
            }
            case ERROR -> {
                targetPrimary = 0xFFD94A38;
                targetSecondary = 0xFFFF9B54;
            }
            case HIDDEN -> {
                targetPrimary = 0xFF283A8A;
                targetSecondary = 0xFF5D7DF2;
            }
        }
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        if (state == OrbVisualState.HIDDEN) {
            return;
        }
        float cx = getWidth() * 0.5f;
        float cy = getHeight() * 0.5f;
        float coreR = CORE_RADIUS_DP * density;
        float breath = (float) Math.sin(phase * 2.2f);
        float dynamicR = switch (state) {
            case SPEAKING -> coreR * (1f + 0.045f * (float) Math.sin(phase * 7.5f));
            case LISTENING_ACTIVE -> coreR * (1f + 0.055f * smoothAudioLevel);
            case AMBIENT_OBSERVING, AMBIENT_IDLE -> coreR * (1f + 0.02f * breath);
            default -> coreR;
        };

        drawAura(canvas, cx, cy, dynamicR);
        drawOuterRing(canvas, cx, cy, dynamicR);
        drawCoreSphere(canvas, cx, cy, dynamicR);
        drawEyes(canvas, cx, cy, dynamicR);
        if (hasVideo && (state == OrbVisualState.AMBIENT_OBSERVING
                || state == OrbVisualState.LISTENING_ACTIVE
                || state == OrbVisualState.SPEAKING)) {
            drawVisionBadge(canvas, cx, cy, dynamicR);
        }
        if (state == OrbVisualState.MUTED) {
            drawMuteBadge(canvas, cx, cy, dynamicR);
        }
    }

    private void drawAura(Canvas canvas, float cx, float cy, float coreR) {
        float auraR = coreR + (state == OrbVisualState.MUTED ? 5f : 9f) * density;
        int alpha = state == OrbVisualState.MUTED ? 55 : 110;
        auraPaint.setShader(new RadialGradient(
                cx, cy, auraR,
                new int[]{ColorUtils.setAlphaComponent(currentSecondary, alpha), Color.TRANSPARENT},
                new float[]{0.55f, 1f},
                Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, auraR, auraPaint);
        auraPaint.setShader(null);
    }

    private void drawOuterRing(Canvas canvas, float cx, float cy, float coreR) {
        float ringR = coreR + 3.2f * density;
        arcRect.set(cx - ringR, cy - ringR, cx + ringR, cy + ringR);
        switch (state) {
            case CONNECTING -> {
                ringPaint.setStrokeWidth(2.4f * density);
                ringPaint.setShader(new SweepGradient(cx, cy,
                        new int[]{Color.TRANSPARENT, currentSecondary, currentPrimary},
                        new float[]{0f, 0.7f, 1f}));
                canvas.save();
                canvas.rotate((phase * 220f) % 360f, cx, cy);
                canvas.drawArc(arcRect, 0f, 250f, false, ringPaint);
                canvas.restore();
                ringPaint.setShader(null);
            }
            case LISTENING_ACTIVE -> {
                float p1 = (phase * 0.9f) % 1f;
                float p2 = ((phase * 0.9f) + 0.5f) % 1f;
                drawRipple(canvas, cx, cy, coreR, p1);
                drawRipple(canvas, cx, cy, coreR, p2);
            }
            case THINKING -> {
                ringPaint.setStrokeWidth(1.4f * density);
                ringPaint.setColor(ColorUtils.setAlphaComponent(currentSecondary, 110));
                canvas.drawCircle(cx, cy, ringR, ringPaint);
                float a1 = phase * 3.4f;
                float a2 = a1 + (float) Math.PI;
                badgePaint.setColor(0xFFFFFFFF);
                canvas.drawCircle(cx + ringR * (float) Math.cos(a1), cy + ringR * (float) Math.sin(a1), 2.8f * density, badgePaint);
                badgePaint.setColor(currentSecondary);
                canvas.drawCircle(cx + ringR * (float) Math.cos(a2), cy + ringR * (float) Math.sin(a2), 2.0f * density, badgePaint);
            }
            case SPEAKING -> {
                float wave = 0.5f + 0.5f * (float) Math.sin(phase * 8.5f);
                ringPaint.setStrokeWidth((1.8f + 1.4f * wave) * density);
                ringPaint.setColor(ColorUtils.setAlphaComponent(currentSecondary, 180));
                canvas.drawCircle(cx, cy, ringR + 1.4f * wave * density, ringPaint);
            }
            case AMBIENT_OBSERVING, AMBIENT_IDLE -> {
                float pulse = 0.5f + 0.5f * (float) Math.sin(phase * 2.2f);
                ringPaint.setStrokeWidth(1.5f * density);
                ringPaint.setColor(ColorUtils.setAlphaComponent(currentSecondary, (int) (80 + 90 * pulse)));
                canvas.drawCircle(cx, cy, ringR, ringPaint);
            }
            case MUTED -> {
                ringPaint.setStrokeWidth(1.3f * density);
                ringPaint.setColor(ColorUtils.setAlphaComponent(currentSecondary, 130));
                canvas.drawCircle(cx, cy, ringR, ringPaint);
            }
            case ERROR -> {
                float alert = 0.5f + 0.5f * (float) Math.sin(phase * 5.2f);
                ringPaint.setStrokeWidth(2.2f * density);
                ringPaint.setColor(ColorUtils.setAlphaComponent(0xFFFF6B57, (int) (130 + 120 * alert)));
                canvas.drawCircle(cx, cy, ringR, ringPaint);
            }
            case HIDDEN -> {
            }
        }
    }

    private void drawRipple(Canvas canvas, float cx, float cy, float coreR, float progress) {
        float r = coreR + (2f + progress * (7.5f + 3f * smoothAudioLevel)) * density;
        ringPaint.setStrokeWidth((2.0f * (1f - progress * 0.5f)) * density);
        ringPaint.setColor(ColorUtils.setAlphaComponent(currentSecondary, (int) (190 * (1f - progress))));
        canvas.drawCircle(cx, cy, r, ringPaint);
    }

    private void drawCoreSphere(Canvas canvas, float cx, float cy, float coreR) {
        int deep = ColorUtils.blendARGB(currentPrimary, 0xFF0A1024, 0.35f);
        corePaint.setShader(new RadialGradient(
                cx - coreR * 0.32f, cy - coreR * 0.35f, coreR * 1.45f,
                new int[]{currentSecondary, currentPrimary, deep},
                new float[]{0f, 0.58f, 1f},
                Shader.TileMode.CLAMP));
        canvas.drawCircle(cx, cy, coreR, corePaint);
        corePaint.setShader(null);

        // 左上角琉璃高光
        highlightPaint.setShader(new RadialGradient(
                cx - coreR * 0.35f, cy - coreR * 0.42f, coreR * 0.52f,
                new int[]{0x88FFFFFF, Color.TRANSPARENT},
                new float[]{0f, 1f},
                Shader.TileMode.CLAMP));
        canvas.drawCircle(cx - coreR * 0.24f, cy - coreR * 0.30f, coreR * 0.48f, highlightPaint);
        highlightPaint.setShader(null);
    }

    private void drawEyes(Canvas canvas, float cx, float cy, float coreR) {
        float eyeOffsetX = coreR * 0.30f;
        float eyeY = cy + coreR * 0.04f;
        float blinkCycle = phase % 3.6f;
        float blinkScale = (blinkCycle > 3.42f)
                ? Math.max(0.15f, Math.abs((blinkCycle - 3.51f) / 0.09f)) : 1f;

        switch (state) {
            case CONNECTING -> {
                eyePaint.setStyle(Paint.Style.FILL);
                float lR = (2.2f + 0.9f * (float) Math.sin(phase * 5.0f)) * density;
                float rR = (2.2f + 0.9f * (float) Math.sin(phase * 5.0f + 1.4f)) * density;
                canvas.drawCircle(cx - eyeOffsetX, eyeY, lR, eyePaint);
                canvas.drawCircle(cx + eyeOffsetX, eyeY, rR, eyePaint);
            }
            case AMBIENT_OBSERVING -> {
                eyePaint.setStyle(Paint.Style.FILL);
                float scanX = (float) Math.sin(phase * 1.1f) * 1.6f * density;
                drawCapsuleEye(canvas, cx - eyeOffsetX + scanX, eyeY, 2.3f * density, 4.0f * density * blinkScale);
                drawCapsuleEye(canvas, cx + eyeOffsetX + scanX, eyeY, 2.3f * density, 4.0f * density * blinkScale);
            }
            case AMBIENT_IDLE -> {
                eyePaint.setStyle(Paint.Style.STROKE);
                eyePaint.setStrokeWidth(2.2f * density);
                drawArcEye(canvas, cx - eyeOffsetX, eyeY, 3.6f * density, true);
                drawArcEye(canvas, cx + eyeOffsetX, eyeY, 3.6f * density, true);
            }
            case LISTENING_ACTIVE -> {
                eyePaint.setStyle(Paint.Style.FILL);
                float lift = -1.2f * smoothAudioLevel * density;
                float h = (4.6f + 1.4f * smoothAudioLevel) * density;
                drawCapsuleEye(canvas, cx - eyeOffsetX, eyeY + lift, 2.7f * density, h);
                drawCapsuleEye(canvas, cx + eyeOffsetX, eyeY + lift, 2.7f * density, h);
            }
            case THINKING -> {
                eyePaint.setStyle(Paint.Style.FILL);
                float lookUp = -1.8f * density;
                drawCapsuleEye(canvas, cx - eyeOffsetX, eyeY + lookUp, 2.1f * density, 3.0f * density);
                drawCapsuleEye(canvas, cx + eyeOffsetX, eyeY + lookUp - 0.8f * density, 2.8f * density, 4.4f * density);
            }
            case SPEAKING -> {
                eyePaint.setStyle(Paint.Style.STROKE);
                eyePaint.setStrokeWidth(2.4f * density);
                float bounce = -1.3f * (float) Math.abs(Math.sin(phase * 6.5f)) * density;
                drawSmileEye(canvas, cx - eyeOffsetX, eyeY + bounce, 3.8f * density);
                drawSmileEye(canvas, cx + eyeOffsetX, eyeY + bounce, 3.8f * density);
            }
            case MUTED -> {
                // 休眠平直短线眼眸
                eyePaint.setStyle(Paint.Style.STROKE);
                eyePaint.setStrokeWidth(2.2f * density);
                float halfW = 3.2f * density;
                canvas.drawLine(cx - eyeOffsetX - halfW, eyeY, cx - eyeOffsetX + halfW, eyeY, eyePaint);
                canvas.drawLine(cx + eyeOffsetX - halfW, eyeY, cx + eyeOffsetX + halfW, eyeY, eyePaint);
            }
            case ERROR -> {
                eyePaint.setStyle(Paint.Style.STROKE);
                eyePaint.setStrokeWidth(2.2f * density);
                float halfW = 3.4f * density;
                canvas.drawLine(cx - eyeOffsetX - halfW, eyeY - 1.5f * density,
                        cx - eyeOffsetX + halfW, eyeY + 1.5f * density, eyePaint);
                canvas.drawLine(cx + eyeOffsetX - halfW, eyeY + 1.5f * density,
                        cx + eyeOffsetX + halfW, eyeY - 1.5f * density, eyePaint);
            }
            case HIDDEN -> {
            }
        }
    }

    private void drawCapsuleEye(Canvas canvas, float x, float y, float rx, float ry) {
        eyeRect.set(x - rx, y - ry, x + rx, y + ry);
        canvas.drawRoundRect(eyeRect, rx, rx, eyePaint);
    }

    private void drawArcEye(Canvas canvas, float x, float y, float r, boolean gentle) {
        eyeRect.set(x - r, y - r * 0.55f, x + r, y + r * 0.55f);
        canvas.drawArc(eyeRect, gentle ? 15f : 0f, gentle ? 150f : 180f, false, eyePaint);
    }

    private void drawSmileEye(Canvas canvas, float x, float y, float halfW) {
        eyePath.reset();
        eyePath.moveTo(x - halfW, y + 1.2f * density);
        eyePath.quadTo(x, y - 4.2f * density, x + halfW, y + 1.2f * density);
        canvas.drawPath(eyePath, eyePaint);
    }

    private void drawVisionBadge(Canvas canvas, float cx, float cy, float coreR) {
        float bx = cx + coreR * 0.68f;
        float by = cy - coreR * 0.68f;
        badgePaint.setColor(0xFF0A1426);
        canvas.drawCircle(bx, by, 4.6f * density, badgePaint);
        badgePaint.setColor(0xFF2FE6C8);
        canvas.drawCircle(bx, by, 3.0f * density, badgePaint);
    }

    private void drawMuteBadge(Canvas canvas, float cx, float cy, float coreR) {
        float bx = cx + coreR * 0.68f;
        float by = cy + coreR * 0.68f;
        badgePaint.setColor(0xFF1F2633);
        canvas.drawCircle(bx, by, 6.0f * density, badgePaint);
        badgePaint.setColor(0xFFD94A38);
        canvas.drawCircle(bx, by, 4.8f * density, badgePaint);
        slashPaint.setStrokeWidth(1.5f * density);
        float d = 2.4f * density;
        canvas.drawLine(bx - d, by - d, bx + d, by + d, slashPaint);
    }
}
