package com.ggec.iot.ui.ai.orb;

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
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

/**
 * 统一 AI 形象 14 态专属矢量渲染视图（响应式等比缩放，覆盖 68dp 悬浮球、88dp 空态与 240dp 通话页中心）：
 * <ul>
 *   <li>外层状态光环：14 种状态各具专属几何/动效（12 段静止虚线、雷达单弧、脉冲唤醒、彗星旋弧、翡翠双环、
 *       靛青双波纹、四角取景框、声波双涟漪、双星公转、律动厚环、静止灰环、双断弧缓转、极淡单静环、红脉冲环）；</li>
 *   <li>核心琉璃珠体：14 套专属双色径向渐变 + 左上角琉璃高光；</li>
 *   <li>灵动双眸：14 种状态独立眼眸形态 + 自然眨眼与微扫视，彻底杜绝未接通/已接通/静默/结束态撞脸；</li>
 *   <li>微标：右上角视觉感知青绿镜头微标、右下角红底静音斜杠微标。</li>
 * </ul>
 */
public final class AiAvatarOrbView extends View {

    private static final float TOTAL_SIZE_DP = 68f;
    private static final float CORE_RADIUS_DP = 24f;
    private static final float[] AURA_STOPS = {0.55f, 1f};
    private static final float[] CORE_STOPS = {0f, 0.58f, 1f};
    private static final int[] HIGHLIGHT_COLORS = {0x88FFFFFF, Color.TRANSPARENT};
    private static final float[] HIGHLIGHT_STOPS = {0f, 1f};
    private static final float[] SWEEP_STOPS = {0f, 0.7f, 1f};

    private final float density;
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
    private final int[] auraColors = new int[2];
    private final int[] coreColors = new int[3];
    private final int[] sweepColors = new int[3];

    @Nullable
    private RadialGradient cachedAuraShader;
    private float cachedAuraCx = Float.NaN;
    private float cachedAuraCy = Float.NaN;
    private float cachedAuraR = Float.NaN;
    private int cachedAuraColor;

    @Nullable
    private RadialGradient cachedCoreShader;
    private float cachedCoreCx = Float.NaN;
    private float cachedCoreCy = Float.NaN;
    private float cachedCoreR = Float.NaN;
    private int cachedCorePrimary;
    private int cachedCoreSecondary;

    @Nullable
    private RadialGradient cachedHighlightShader;
    private float cachedHlCx = Float.NaN;
    private float cachedHlCy = Float.NaN;
    private float cachedHlR = Float.NaN;

    @Nullable
    private SweepGradient cachedSweepShader;
    private float cachedSweepCx = Float.NaN;
    private float cachedSweepCy = Float.NaN;
    private int cachedSweepPrimary;
    private int cachedSweepSecondary;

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

    private float targetGazeX;
    private float targetGazeY;
    private float smoothGazeX;
    private float smoothGazeY;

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
        if (nextState == OrbVisualState.HIDDEN
                || (isStaticState(nextState) && colorsConverged() && gazeConverged())) {
            if (isStaticState(nextState)) {
                smoothAudioLevel = 0f;
            }
            stopTicker();
        } else if (isAttachedToWindow()) {
            startTicker();
        }
        invalidate();
    }

    /**
     * 设置双眸微扫视偏移（归一化 [-1, 1]），用于悬浮球拖拽与贴边飞行时的灵动视线跟随；
     * 未调用时默认保持 (0, 0)，不影响通话页与空态渲染。
     */
    public void setGazeOffset(float normalizedX, float normalizedY) {
        float nx = Float.isNaN(normalizedX) ? 0f : Math.max(-1f, Math.min(1f, normalizedX));
        float ny = Float.isNaN(normalizedY) ? 0f : Math.max(-1f, Math.min(1f, normalizedY));
        if (Math.abs(targetGazeX - nx) < 0.004f && Math.abs(targetGazeY - ny) < 0.004f) {
            return;
        }
        targetGazeX = nx;
        targetGazeY = ny;
        if (state != OrbVisualState.HIDDEN && isAttachedToWindow() && !gazeConverged()) {
            startTicker();
        }
        invalidate();
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int defaultPx = Math.round(TOTAL_SIZE_DP * density);
        int w = resolveSize(defaultPx, widthMeasureSpec);
        int h = resolveSize(defaultPx, heightMeasureSpec);
        int size = Math.min(w, h);
        setMeasuredDimension(size, size);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (state != OrbVisualState.HIDDEN
                && !(isStaticState(state) && colorsConverged() && gazeConverged())) {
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
        currentPrimary = lerpArgbConverging(currentPrimary, targetPrimary, colorLerp);
        currentSecondary = lerpArgbConverging(currentSecondary, targetSecondary, colorLerp);
        smoothAudioLevel += (targetAudioLevel - smoothAudioLevel) * Math.min(1f, dt * 12f);
        float gazeLerp = Math.min(1f, dt * 14f);
        smoothGazeX = lerpFloatConverging(smoothGazeX, targetGazeX, gazeLerp);
        smoothGazeY = lerpFloatConverging(smoothGazeY, targetGazeY, gazeLerp);
        invalidate();

        if (isStaticState(state) && colorsConverged() && gazeConverged()) {
            smoothAudioLevel = 0f;
            stopTicker();
        }
    }

    private static boolean isStaticState(@NonNull OrbVisualState s) {
        return s == OrbVisualState.ENDED
                || s == OrbVisualState.MUTED
                || s == OrbVisualState.PAUSED;
    }

    private boolean colorsConverged() {
        return currentPrimary == targetPrimary && currentSecondary == targetSecondary;
    }

    private boolean gazeConverged() {
        return Math.abs(smoothGazeX - targetGazeX) < 0.005f
                && Math.abs(smoothGazeY - targetGazeY) < 0.005f;
    }

    private static float lerpFloatConverging(float from, float to, float fraction) {
        float diff = to - from;
        if (Math.abs(diff) < 0.005f || fraction >= 1f) {
            return to;
        }
        return from + diff * fraction;
    }

    private static int lerpArgbConverging(int from, int to, float fraction) {
        if (from == to || fraction >= 1f) {
            return to;
        }
        int a = lerpChannel((from >>> 24) & 0xFF, (to >>> 24) & 0xFF, fraction);
        int r = lerpChannel((from >>> 16) & 0xFF, (to >>> 16) & 0xFF, fraction);
        int g = lerpChannel((from >>> 8) & 0xFF, (to >>> 8) & 0xFF, fraction);
        int b = lerpChannel(from & 0xFF, to & 0xFF, fraction);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private static int lerpChannel(int start, int end, float fraction) {
        int diff = end - start;
        if (Math.abs(diff) <= 2) {
            return end;
        }
        int step = Math.round(diff * fraction);
        if (step == 0) {
            step = diff > 0 ? 1 : -1;
        }
        return start + step;
    }

    private void applyTargetPalette(@NonNull OrbVisualState s) {
        switch (s) {
            case IDLE_READY -> {
                // 未接通 / 空态：深星空蓝（配 12 段静止虚线环）
                targetPrimary = 0xFF24347A;
                targetSecondary = 0xFF5B7CFA;
            }
            case WAKEUP_STANDBY -> {
                // 离线待命唤醒：暗夜深青（配雷达慢扫单弧）
                targetPrimary = 0xFF162B47;
                targetSecondary = 0xFF3E7B96;
            }
            case WAKING -> {
                // 唤醒确认中：冰川电青
                targetPrimary = 0xFF147EC8;
                targetSecondary = 0xFF70F3FF;
            }
            case CONNECTING -> {
                // 正在接通：钴蓝
                targetPrimary = 0xFF365DFF;
                targetSecondary = 0xFF82A6FF;
            }
            case CONNECTED_READY -> {
                // 云端已接通热备待命（触摸触发就绪）：清澈翡翠绿（一眼区别于未接通、静默聆听与已结束）
                targetPrimary = 0xFF0D6E59;
                targetSecondary = 0xFF2CE5A7;
            }
            case SILENT_LISTENING -> {
                // 纯音频静默聆听：深海靛青
                targetPrimary = 0xFF184E77;
                targetSecondary = 0xFF38B6C8;
            }
            case VISUAL_OBSERVING -> {
                // 视觉感知中：极光青碧（配四角取景框与镜头微标）
                targetPrimary = 0xFF0B7A8A;
                targetSecondary = 0xFF2EF2CE;
            }
            case LISTENING_ACTIVE -> {
                // 正在聆听（自由说 / UI按住 / 物理VAD 统一归口）：亮天海蓝
                targetPrimary = 0xFF1760FF;
                targetSecondary = 0xFF33DCFF;
            }
            case THINKING -> {
                // 正在思考：星云紫罗兰
                targetPrimary = 0xFF5D35F0;
                targetSecondary = 0xFFB080FF;
            }
            case SPEAKING -> {
                // 正在播报：活力蓝绿
                targetPrimary = 0xFF1E78FF;
                targetSecondary = 0xFF3CF5D0;
            }
            case MUTED -> {
                // 麦克风静音：冷静石板灰
                targetPrimary = 0xFF4A5468;
                targetSecondary = 0xFF8591A6;
            }
            case PAUSED -> {
                // 陪伴已暂停（与闭麦严格正交）：静谧暮紫蓝
                targetPrimary = 0xFF3A4166;
                targetSecondary = 0xFF7D89B8;
            }
            case SUSPENDED -> {
                // 弱网挂起 / 正在重连：琥珀暖橙
                targetPrimary = 0xFFB97422;
                targetSecondary = 0xFFFFB84D;
            }
            case ENDED -> {
                // 通话正常结束：静谧夜暮灰蓝（完全静止单细环 + 舒缓闭目休息弧，全系统唯一闭目态）
                targetPrimary = 0xFF25314D;
                targetSecondary = 0xFF5A6E96;
            }
            case ERROR -> {
                // 真实错误态：珊瑚警示红橙
                targetPrimary = 0xFFD84534;
                targetSecondary = 0xFFFF9550;
            }
            case HIDDEN -> {
                targetPrimary = 0xFF24347A;
                targetSecondary = 0xFF5B7CFA;
            }
        }
    }

    @Override
    protected void onDraw(@NonNull Canvas canvas) {
        super.onDraw(canvas);
        if (state == OrbVisualState.HIDDEN) {
            return;
        }
        float minDim = Math.min(getWidth(), getHeight());
        if (minDim <= 0f) {
            return;
        }
        // 等比逻辑单位：68dp 时 unit == density；240dp 时按比例放大，所有图形元素完全一致
        float unit = minDim / TOTAL_SIZE_DP;
        float cx = getWidth() * 0.5f;
        float cy = getHeight() * 0.5f;
        float coreR = CORE_RADIUS_DP * unit;
        float breath = (float) Math.sin(phase * 2.0f);
        float dynamicR = switch (state) {
            case SPEAKING -> coreR * (1f + 0.045f * (float) Math.sin(phase * 7.5f));
            case LISTENING_ACTIVE -> coreR * (1f + 0.055f * smoothAudioLevel);
            case WAKING -> coreR * (1f + 0.038f * (float) Math.sin(phase * 5.0f));
            case CONNECTED_READY -> coreR * (1f + 0.014f * (float) Math.sin(phase * 1.5f));
            case SILENT_LISTENING, VISUAL_OBSERVING -> coreR * (1f + 0.018f * breath);
            case WAKEUP_STANDBY -> coreR * (1f + 0.008f * (float) Math.sin(phase * 1.0f));
            case IDLE_READY, ENDED, MUTED, PAUSED, CONNECTING, THINKING, SUSPENDED, ERROR, HIDDEN -> coreR;
        };

        drawAura(canvas, cx, cy, dynamicR, unit);
        drawOuterRing(canvas, cx, cy, dynamicR, unit);
        drawCoreSphere(canvas, cx, cy, dynamicR);
        drawEyes(canvas, cx, cy, dynamicR, unit);
        if (hasVideo && (state == OrbVisualState.VISUAL_OBSERVING
                || state == OrbVisualState.SILENT_LISTENING
                || state == OrbVisualState.LISTENING_ACTIVE
                || state == OrbVisualState.SPEAKING)) {
            drawVisionBadge(canvas, cx, cy, dynamicR, unit);
        }
        if (state == OrbVisualState.MUTED) {
            drawMuteBadge(canvas, cx, cy, dynamicR, unit);
        }
    }

    private void drawAura(Canvas canvas, float cx, float cy, float coreR, float unit) {
        boolean subdued = state == OrbVisualState.MUTED
                || state == OrbVisualState.PAUSED
                || state == OrbVisualState.ENDED
                || state == OrbVisualState.IDLE_READY
                || state == OrbVisualState.WAKEUP_STANDBY;
        float auraR = coreR + (subdued ? 5.2f : 9f) * unit;
        int alpha = switch (state) {
            case ENDED -> 46;
            case IDLE_READY -> 52;
            case WAKEUP_STANDBY -> 44;
            case MUTED, PAUSED -> 50;
            case CONNECTED_READY -> 96;
            case SILENT_LISTENING -> 85;
            default -> 112;
        };
        int auraColor = ColorUtils.setAlphaComponent(currentSecondary, alpha);
        if (cachedAuraShader == null
                || cachedAuraCx != cx
                || cachedAuraCy != cy
                || cachedAuraR != auraR
                || cachedAuraColor != auraColor) {
            auraColors[0] = auraColor;
            auraColors[1] = Color.TRANSPARENT;
            cachedAuraShader = new RadialGradient(
                    cx, cy, auraR, auraColors, AURA_STOPS, Shader.TileMode.CLAMP);
            cachedAuraCx = cx;
            cachedAuraCy = cy;
            cachedAuraR = auraR;
            cachedAuraColor = auraColor;
        }
        auraPaint.setShader(cachedAuraShader);
        canvas.drawCircle(cx, cy, auraR, auraPaint);
        auraPaint.setShader(null);
    }

    private void drawOuterRing(Canvas canvas, float cx, float cy, float coreR, float unit) {
        float ringR = coreR + 3.2f * unit;
        arcRect.set(cx - ringR, cy - ringR, cx + ringR, cy + ringR);
        switch (state) {
            case IDLE_READY -> {
                // 12 段静止虚线细环：清晰表达“未接通 / 准备就绪”
                ringPaint.setStrokeWidth(1.4f * unit);
                ringPaint.setColor(ColorUtils.setAlphaComponent(currentSecondary, 118));
                for (int i = 0; i < 12; i++) {
                    canvas.drawArc(arcRect, i * 30f + 4f, 18f, false, ringPaint);
                }
            }
            case WAKEUP_STANDBY -> {
                // 离线待命底环 + 单扇区雷达微光慢扫弧
                ringPaint.setStrokeWidth(1.0f * unit);
                ringPaint.setColor(ColorUtils.setAlphaComponent(currentSecondary, 52));
                canvas.drawCircle(cx, cy, ringR, ringPaint);
                ringPaint.setStrokeWidth(1.8f * unit);
                ringPaint.setColor(ColorUtils.setAlphaComponent(currentSecondary, 155));
                canvas.save();
                canvas.rotate((phase * 48f) % 360f, cx, cy);
                canvas.drawArc(arcRect, 0f, 68f, false, ringPaint);
                canvas.restore();
            }
            case CONNECTING -> {
                ringPaint.setStrokeWidth(2.4f * unit);
                if (cachedSweepShader == null
                        || cachedSweepCx != cx
                        || cachedSweepCy != cy
                        || cachedSweepPrimary != currentPrimary
                        || cachedSweepSecondary != currentSecondary) {
                    sweepColors[0] = Color.TRANSPARENT;
                    sweepColors[1] = currentSecondary;
                    sweepColors[2] = currentPrimary;
                    cachedSweepShader = new SweepGradient(cx, cy, sweepColors, SWEEP_STOPS);
                    cachedSweepCx = cx;
                    cachedSweepCy = cy;
                    cachedSweepPrimary = currentPrimary;
                    cachedSweepSecondary = currentSecondary;
                }
                ringPaint.setShader(cachedSweepShader);
                canvas.save();
                canvas.rotate((phase * 220f) % 360f, cx, cy);
                canvas.drawArc(arcRect, 0f, 250f, false, ringPaint);
                canvas.restore();
                ringPaint.setShader(null);
            }
            case CONNECTED_READY -> {
                // 双层常亮翡翠细环：直观表达「云端通路已接通，按住即可发即时消息」
                float glow = 0.5f + 0.5f * (float) Math.sin(phase * 1.5f);
                ringPaint.setStrokeWidth(1.8f * unit);
                ringPaint.setColor(ColorUtils.setAlphaComponent(currentSecondary, 195));
                canvas.drawCircle(cx, cy, ringR, ringPaint);
                ringPaint.setStrokeWidth(1.0f * unit);
                ringPaint.setColor(ColorUtils.setAlphaComponent(currentSecondary, (int) (70 + 45 * glow)));
                canvas.drawCircle(cx, cy, ringR + 2.8f * unit, ringPaint);
            }
            case WAKING -> {
                float p = (phase * 1.4f) % 1f;
                drawRipple(canvas, cx, cy, coreR, p, unit);
                ringPaint.setStrokeWidth(1.8f * unit);
                ringPaint.setColor(ColorUtils.setAlphaComponent(currentSecondary, 175));
                canvas.drawCircle(cx, cy, ringR, ringPaint);
            }
            case LISTENING_ACTIVE -> {
                float p1 = (phase * 0.9f) % 1f;
                float p2 = ((phase * 0.9f) + 0.5f) % 1f;
                drawRipple(canvas, cx, cy, coreR, p1, unit);
                drawRipple(canvas, cx, cy, coreR, p2, unit);
            }
            case THINKING -> {
                ringPaint.setStrokeWidth(1.4f * unit);
                ringPaint.setColor(ColorUtils.setAlphaComponent(currentSecondary, 110));
                canvas.drawCircle(cx, cy, ringR, ringPaint);
                float a1 = phase * 3.4f;
                float a2 = a1 + (float) Math.PI;
                badgePaint.setColor(0xFFFFFFFF);
                canvas.drawCircle(cx + ringR * (float) Math.cos(a1), cy + ringR * (float) Math.sin(a1), 2.8f * unit, badgePaint);
                badgePaint.setColor(currentSecondary);
                canvas.drawCircle(cx + ringR * (float) Math.cos(a2), cy + ringR * (float) Math.sin(a2), 2.0f * unit, badgePaint);
            }
            case SPEAKING -> {
                float wave = 0.5f + 0.5f * (float) Math.sin(phase * 8.5f);
                ringPaint.setStrokeWidth((1.8f + 1.4f * wave) * unit);
                ringPaint.setColor(ColorUtils.setAlphaComponent(currentSecondary, 180));
                canvas.drawCircle(cx, cy, ringR + 1.4f * wave * unit, ringPaint);
            }
            case SILENT_LISTENING -> {
                // 双层柔和靛青同心波纹呼吸环，直观传达「静默聆听中（不打扰）」
                float pulse = 0.5f + 0.5f * (float) Math.sin(phase * 1.6f);
                ringPaint.setStrokeWidth(1.5f * unit);
                ringPaint.setColor(ColorUtils.setAlphaComponent(currentSecondary, (int) (75 + 75 * pulse)));
                canvas.drawCircle(cx, cy, ringR, ringPaint);
                ringPaint.setStrokeWidth(1.0f * unit);
                ringPaint.setColor(ColorUtils.setAlphaComponent(currentSecondary, (int) (40 + 45 * (1f - pulse))));
                canvas.drawCircle(cx, cy, ringR + (2.6f + 1.4f * pulse) * unit, ringPaint);
            }
            case VISUAL_OBSERVING -> {
                // 四角相机取景框动态光弧（4×42°），一眼识别「视觉感知中」
                float pulse = 0.5f + 0.5f * (float) Math.sin(phase * 2.2f);
                float vr = ringR + 0.8f * pulse * unit;
                arcRect.set(cx - vr, cy - vr, cx + vr, cy + vr);
                ringPaint.setStrokeWidth(2.0f * unit);
                ringPaint.setColor(ColorUtils.setAlphaComponent(currentSecondary, (int) (135 + 85 * pulse)));
                for (int i = 0; i < 4; i++) {
                    canvas.drawArc(arcRect, 24f + i * 90f, 42f, false, ringPaint);
                }
            }
            case SUSPENDED -> {
                // 琥珀暖橙对称双断弧缓转，表达「弱网挂起 / 正在重连」
                ringPaint.setStrokeWidth(1.9f * unit);
                ringPaint.setColor(ColorUtils.setAlphaComponent(currentSecondary, 185));
                canvas.save();
                canvas.rotate((phase * 85f) % 360f, cx, cy);
                canvas.drawArc(arcRect, 0f, 115f, false, ringPaint);
                canvas.drawArc(arcRect, 180f, 115f, false, ringPaint);
                canvas.restore();
            }
            case ENDED -> {
                // 极淡完全静止单细环：清晰传达通话已安全结束（零旋转、零呼吸）
                ringPaint.setStrokeWidth(1.1f * unit);
                ringPaint.setColor(ColorUtils.setAlphaComponent(currentSecondary, 82));
                canvas.drawCircle(cx, cy, ringR, ringPaint);
            }
            case MUTED -> {
                ringPaint.setStrokeWidth(1.3f * unit);
                ringPaint.setColor(ColorUtils.setAlphaComponent(currentSecondary, 130));
                canvas.drawCircle(cx, cy, ringR, ringPaint);
            }
            case PAUSED -> {
                // 双半圆静谧暂停环：区别于静音的闭麦斜杠
                ringPaint.setStrokeWidth(1.5f * unit);
                ringPaint.setColor(ColorUtils.setAlphaComponent(currentSecondary, 145));
                canvas.drawArc(arcRect, -70f, 140f, false, ringPaint);
                canvas.drawArc(arcRect, 110f, 140f, false, ringPaint);
            }
            case ERROR -> {
                float alert = 0.5f + 0.5f * (float) Math.sin(phase * 5.2f);
                ringPaint.setStrokeWidth(2.2f * unit);
                ringPaint.setColor(ColorUtils.setAlphaComponent(0xFFFF6B57, (int) (130 + 120 * alert)));
                canvas.drawCircle(cx, cy, ringR, ringPaint);
            }
            case HIDDEN -> {
            }
        }
    }

    private void drawRipple(Canvas canvas, float cx, float cy, float coreR, float progress, float unit) {
        float r = coreR + (2f + progress * (7.5f + 3f * smoothAudioLevel)) * unit;
        ringPaint.setStrokeWidth((2.0f * (1f - progress * 0.5f)) * unit);
        ringPaint.setColor(ColorUtils.setAlphaComponent(currentSecondary, (int) (190 * (1f - progress))));
        canvas.drawCircle(cx, cy, r, ringPaint);
    }

    private void drawCoreSphere(Canvas canvas, float cx, float cy, float coreR) {
        if (cachedCoreShader == null
                || cachedCoreCx != cx
                || cachedCoreCy != cy
                || cachedCoreR != coreR
                || cachedCorePrimary != currentPrimary
                || cachedCoreSecondary != currentSecondary) {
            int deep = ColorUtils.blendARGB(currentPrimary, 0xFF0A1024, 0.35f);
            coreColors[0] = currentSecondary;
            coreColors[1] = currentPrimary;
            coreColors[2] = deep;
            cachedCoreShader = new RadialGradient(
                    cx - coreR * 0.32f, cy - coreR * 0.35f, coreR * 1.45f,
                    coreColors, CORE_STOPS, Shader.TileMode.CLAMP);
            cachedCoreCx = cx;
            cachedCoreCy = cy;
            cachedCoreR = coreR;
            cachedCorePrimary = currentPrimary;
            cachedCoreSecondary = currentSecondary;
        }
        corePaint.setShader(cachedCoreShader);
        canvas.drawCircle(cx, cy, coreR, corePaint);
        corePaint.setShader(null);

        // 左上角琉璃高光
        if (cachedHighlightShader == null
                || cachedHlCx != cx
                || cachedHlCy != cy
                || cachedHlR != coreR) {
            cachedHighlightShader = new RadialGradient(
                    cx - coreR * 0.35f, cy - coreR * 0.42f, coreR * 0.52f,
                    HIGHLIGHT_COLORS, HIGHLIGHT_STOPS, Shader.TileMode.CLAMP);
            cachedHlCx = cx;
            cachedHlCy = cy;
            cachedHlR = coreR;
        }
        highlightPaint.setShader(cachedHighlightShader);
        canvas.drawCircle(cx - coreR * 0.24f, cy - coreR * 0.30f, coreR * 0.48f, highlightPaint);
        highlightPaint.setShader(null);
    }

    private void drawEyes(Canvas canvas, float cx, float cy, float coreR, float unit) {
        float eyeOffsetX = coreR * 0.30f;
        float gazeCx = cx + smoothGazeX * 2.4f * unit;
        float eyeY = cy + coreR * 0.04f + smoothGazeY * 2.0f * unit;
        cx = gazeCx;
        float blinkCycle = phase % 3.6f;
        float blinkScale = (blinkCycle > 3.42f)
                ? Math.max(0.15f, Math.abs((blinkCycle - 3.51f) / 0.09f)) : 1f;

        switch (state) {
            case IDLE_READY -> {
                // 未接通 / 空态：柔和静态双圆点眸（绝不与已结束闭眼弧撞脸）
                eyePaint.setStyle(Paint.Style.FILL);
                float r = (2.3f + 0.25f * (float) Math.sin(phase * 1.4f)) * unit;
                canvas.drawCircle(cx - eyeOffsetX, eyeY, r, eyePaint);
                canvas.drawCircle(cx + eyeOffsetX, eyeY, r, eyePaint);
            }
            case WAKEUP_STANDBY -> {
                // 离线待命唤醒：轻眯守望双短横（窄于静音线，带微弱呼吸感）
                eyePaint.setStyle(Paint.Style.STROKE);
                eyePaint.setStrokeWidth(1.7f * unit);
                int savedColor = eyePaint.getColor();
                int alpha = (int) (155 + 75 * (0.5f + 0.5f * (float) Math.sin(phase * 1.2f)));
                eyePaint.setColor(ColorUtils.setAlphaComponent(savedColor, alpha));
                float halfW = 2.2f * unit;
                canvas.drawLine(cx - eyeOffsetX - halfW, eyeY + 0.4f * unit, cx - eyeOffsetX + halfW, eyeY + 0.4f * unit, eyePaint);
                canvas.drawLine(cx + eyeOffsetX - halfW, eyeY + 0.4f * unit, cx + eyeOffsetX + halfW, eyeY + 0.4f * unit, eyePaint);
                eyePaint.setColor(savedColor);
            }
            case CONNECTING -> {
                eyePaint.setStyle(Paint.Style.FILL);
                float lR = (2.2f + 0.9f * (float) Math.sin(phase * 5.0f)) * unit;
                float rR = (2.2f + 0.9f * (float) Math.sin(phase * 5.0f + 1.4f)) * unit;
                canvas.drawCircle(cx - eyeOffsetX, eyeY, lR, eyePaint);
                canvas.drawCircle(cx + eyeOffsetX, eyeY, rR, eyePaint);
            }
            case CONNECTED_READY -> {
                // 云端已接通热备（触摸触发就绪）：清澈睁眼圆润双眸（带自然眨眼，清晰传达“已在线就绪”）
                eyePaint.setStyle(Paint.Style.FILL);
                float h = 3.2f * unit * blinkScale;
                drawCapsuleEye(canvas, cx - eyeOffsetX, eyeY, 3.0f * unit, h);
                drawCapsuleEye(canvas, cx + eyeOffsetX, eyeY, 3.0f * unit, h);
            }
            case WAKING -> {
                eyePaint.setStyle(Paint.Style.FILL);
                float openH = (3.8f + 0.9f * (float) Math.sin(phase * 6.0f)) * unit;
                drawCapsuleEye(canvas, cx - eyeOffsetX, eyeY - 0.6f * unit, 2.6f * unit, openH);
                drawCapsuleEye(canvas, cx + eyeOffsetX, eyeY - 0.6f * unit, 2.6f * unit, openH);
            }
            case VISUAL_OBSERVING -> {
                eyePaint.setStyle(Paint.Style.FILL);
                float scanX = (float) Math.sin(phase * 1.1f) * 1.6f * unit;
                drawCapsuleEye(canvas, cx - eyeOffsetX + scanX, eyeY, 2.3f * unit, 4.0f * unit * blinkScale);
                drawCapsuleEye(canvas, cx + eyeOffsetX + scanX, eyeY, 2.3f * unit, 4.0f * unit * blinkScale);
            }
            case SILENT_LISTENING -> {
                // 温和半垂聆听半月眸（上半平直、下半圆弧填充，平静专注且与睁眼/闭眼截然不同）
                eyePaint.setStyle(Paint.Style.FILL);
                drawHalfMoonEye(canvas, cx - eyeOffsetX, eyeY, 3.3f * unit, 2.8f * unit * blinkScale);
                drawHalfMoonEye(canvas, cx + eyeOffsetX, eyeY, 3.3f * unit, 2.8f * unit * blinkScale);
            }
            case ENDED -> {
                // 舒缓闭目休息弧（∪ ∪，全系统唯一闭目休息态，温和谢幕）
                eyePaint.setStyle(Paint.Style.STROKE);
                eyePaint.setStrokeWidth(2.1f * unit);
                drawArcEye(canvas, cx - eyeOffsetX, eyeY + 0.5f * unit, 3.5f * unit, false);
                drawArcEye(canvas, cx + eyeOffsetX, eyeY + 0.5f * unit, 3.5f * unit, false);
            }
            case LISTENING_ACTIVE -> {
                eyePaint.setStyle(Paint.Style.FILL);
                float lift = -1.2f * smoothAudioLevel * unit;
                float h = (4.6f + 1.4f * smoothAudioLevel) * unit;
                drawCapsuleEye(canvas, cx - eyeOffsetX, eyeY + lift, 2.7f * unit, h);
                drawCapsuleEye(canvas, cx + eyeOffsetX, eyeY + lift, 2.7f * unit, h);
            }
            case THINKING -> {
                eyePaint.setStyle(Paint.Style.FILL);
                float lookUp = -1.8f * unit;
                drawCapsuleEye(canvas, cx - eyeOffsetX, eyeY + lookUp, 2.1f * unit, 3.0f * unit);
                drawCapsuleEye(canvas, cx + eyeOffsetX, eyeY + lookUp - 0.8f * unit, 2.8f * unit, 4.4f * unit);
            }
            case SPEAKING -> {
                eyePaint.setStyle(Paint.Style.STROKE);
                eyePaint.setStrokeWidth(2.4f * unit);
                float bounce = -1.3f * (float) Math.abs(Math.sin(phase * 6.5f)) * unit;
                drawSmileEye(canvas, cx - eyeOffsetX, eyeY + bounce, 3.8f * unit, unit);
                drawSmileEye(canvas, cx + eyeOffsetX, eyeY + bounce, 3.8f * unit, unit);
            }
            case SUSPENDED -> {
                eyePaint.setStyle(Paint.Style.FILL);
                float lBob = (float) Math.sin(phase * 3.2f) * 1.1f * unit;
                float rBob = (float) Math.sin(phase * 3.2f + Math.PI) * 1.1f * unit;
                canvas.drawCircle(cx - eyeOffsetX, eyeY + lBob, 2.1f * unit, eyePaint);
                canvas.drawCircle(cx + eyeOffsetX, eyeY + rBob, 2.1f * unit, eyePaint);
            }
            case MUTED -> {
                eyePaint.setStyle(Paint.Style.STROKE);
                eyePaint.setStrokeWidth(2.2f * unit);
                float halfW = 3.2f * unit;
                canvas.drawLine(cx - eyeOffsetX - halfW, eyeY, cx - eyeOffsetX + halfW, eyeY, eyePaint);
                canvas.drawLine(cx + eyeOffsetX - halfW, eyeY, cx + eyeOffsetX + halfW, eyeY, eyePaint);
            }
            case PAUSED -> {
                // 双竖暂停图标眸：一眼区分 PAUSED 与 MUTED
                eyePaint.setStyle(Paint.Style.FILL);
                drawCapsuleEye(canvas, cx - eyeOffsetX * 0.72f, eyeY, 1.8f * unit, 3.8f * unit);
                drawCapsuleEye(canvas, cx + eyeOffsetX * 0.72f, eyeY, 1.8f * unit, 3.8f * unit);
            }
            case ERROR -> {
                eyePaint.setStyle(Paint.Style.STROKE);
                eyePaint.setStrokeWidth(2.2f * unit);
                float halfW = 3.4f * unit;
                canvas.drawLine(cx - eyeOffsetX - halfW, eyeY - 1.5f * unit,
                        cx - eyeOffsetX + halfW, eyeY + 1.5f * unit, eyePaint);
                canvas.drawLine(cx + eyeOffsetX - halfW, eyeY + 1.5f * unit,
                        cx + eyeOffsetX + halfW, eyeY - 1.5f * unit, eyePaint);
            }
            case HIDDEN -> {
            }
        }
    }

    private void drawHalfMoonEye(Canvas canvas, float x, float y, float rx, float ry) {
        eyeRect.set(x - rx, y - ry, x + rx, y + ry);
        canvas.drawArc(eyeRect, 0f, 180f, true, eyePaint);
    }

    private void drawCapsuleEye(Canvas canvas, float x, float y, float rx, float ry) {
        eyeRect.set(x - rx, y - ry, x + rx, y + ry);
        canvas.drawRoundRect(eyeRect, rx, rx, eyePaint);
    }

    private void drawArcEye(Canvas canvas, float x, float y, float r, boolean gentle) {
        eyeRect.set(x - r, y - r * 0.55f, x + r, y + r * 0.55f);
        canvas.drawArc(eyeRect, gentle ? 15f : 0f, gentle ? 150f : 180f, false, eyePaint);
    }

    private void drawSmileEye(Canvas canvas, float x, float y, float halfW, float unit) {
        eyePath.reset();
        eyePath.moveTo(x - halfW, y + 1.2f * unit);
        eyePath.quadTo(x, y - 4.2f * unit, x + halfW, y + 1.2f * unit);
        canvas.drawPath(eyePath, eyePaint);
    }

    private void drawVisionBadge(Canvas canvas, float cx, float cy, float coreR, float unit) {
        float bx = cx + coreR * 0.68f;
        float by = cy - coreR * 0.68f;
        badgePaint.setColor(0xFF0A1426);
        canvas.drawCircle(bx, by, 4.6f * unit, badgePaint);
        badgePaint.setColor(0xFF2FE6C8);
        canvas.drawCircle(bx, by, 3.0f * unit, badgePaint);
    }

    private void drawMuteBadge(Canvas canvas, float cx, float cy, float coreR, float unit) {
        float bx = cx + coreR * 0.68f;
        float by = cy + coreR * 0.68f;
        badgePaint.setColor(0xFF1F2633);
        canvas.drawCircle(bx, by, 6.0f * unit, badgePaint);
        badgePaint.setColor(0xFFD94A38);
        canvas.drawCircle(bx, by, 4.8f * unit, badgePaint);
        slashPaint.setStrokeWidth(1.5f * unit);
        float d = 2.4f * unit;
        canvas.drawLine(bx - d, by - d, bx + d, by + d, slashPaint);
    }
}
