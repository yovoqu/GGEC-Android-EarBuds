package com.ggec.iot.ui.ai.call.subtitle;

import androidx.annotation.NonNull;

/**
 * 字幕抽屉 1D 解析弹簧物理求解器（纯 Java、零 Android 依赖、帧率无关精确闭式解）：
 * <ul>
 *   <li>用于上下拖拽松手吸附、点击展开/收起以及高度重排的连续物理运动；</li>
 *   <li>支持任意初速度 {@code initialVelocity}，实现手指拖拽到吸附落位的零断点速度衔接；</li>
 *   <li>默认采用临界/微过阻尼曲线（{@code dampingRatio = 0.96f}），保证抽屉质感利落柔和、绝不反复弹跳抖动。</li>
 * </ul>
 */
public final class AiSubtitleSheetSpring {

    public record Sample(float value, float velocity, boolean settled) {
    }

    private static final float VALUE_EPSILON = 0.0012f;
    private static final float VELOCITY_EPSILON = 0.015f;
    private static final float MAX_DURATION_SEC = 1.2f;

    /** 展开/收起采用严格临界阻尼弹簧（dampingRatio=1.0），顺滑揭开/收拢、彻底杜绝末段回弹抖动。 */
    public static final float SHEET_STIFFNESS = 320f;
    public static final float SHEET_DAMPING_RATIO = 1.0f;

    /** 高度/视口重排弹簧：严格临界阻尼，零过冲。 */
    public static final float REFLOW_STIFFNESS = 260f;
    public static final float REFLOW_DAMPING_RATIO = 1.0f;

    private final float target;
    private final double y0;
    private final double v0;
    private final double omega0;
    private final double zeta;
    private final double omegaD;
    private final double c1;
    private final double c2;
    private final double r1;
    private final double r2;

    public AiSubtitleSheetSpring(
            float start,
            float target,
            float initialVelocity,
            float stiffness,
            float dampingRatio) {
        this.target = target;
        this.y0 = start - target;
        this.v0 = initialVelocity;
        this.omega0 = Math.sqrt(Math.max(1.0, stiffness));
        this.zeta = Math.max(0.1, dampingRatio);
        if (zeta < 0.9999) {
            this.omegaD = omega0 * Math.sqrt(1.0 - zeta * zeta);
            this.c1 = y0;
            this.c2 = (zeta * omega0 * y0 + v0) / omegaD;
            this.r1 = 0.0;
            this.r2 = 0.0;
        } else if (zeta > 1.0001) {
            double root = omega0 * Math.sqrt(zeta * zeta - 1.0);
            this.r1 = -zeta * omega0 + root;
            this.r2 = -zeta * omega0 - root;
            this.c1 = (v0 - r2 * y0) / (r1 - r2);
            this.c2 = y0 - c1;
            this.omegaD = 0.0;
        } else {
            this.omegaD = 0.0;
            this.c1 = y0;
            this.c2 = v0 + omega0 * y0;
            this.r1 = 0.0;
            this.r2 = 0.0;
        }
    }

    @NonNull
    public Sample evaluate(float elapsedSec) {
        float t = Math.max(0f, elapsedSec);
        if (t >= MAX_DURATION_SEC) {
            return new Sample(target, 0f, true);
        }
        if (Math.abs(y0) <= VALUE_EPSILON && Math.abs(v0) <= VELOCITY_EPSILON) {
            return new Sample(target, 0f, true);
        }
        double disp;
        double vel;
        if (zeta < 0.9999) {
            double decay = Math.exp(-zeta * omega0 * t);
            double cos = Math.cos(omegaD * t);
            double sin = Math.sin(omegaD * t);
            disp = decay * (c1 * cos + c2 * sin);
            vel = decay * ((omegaD * c2 - zeta * omega0 * c1) * cos
                    - (omegaD * c1 + zeta * omega0 * c2) * sin);
        } else if (zeta > 1.0001) {
            double e1 = Math.exp(r1 * t);
            double e2 = Math.exp(r2 * t);
            disp = c1 * e1 + c2 * e2;
            vel = c1 * r1 * e1 + c2 * r2 * e2;
        } else {
            double decay = Math.exp(-omega0 * t);
            disp = decay * (c1 + c2 * t);
            vel = decay * (c2 - omega0 * (c1 + c2 * t));
        }
        float val = (float) (target + disp);
        float v = (float) vel;
        boolean settled = Math.abs(val - target) <= VALUE_EPSILON && Math.abs(v) <= VELOCITY_EPSILON;
        if (settled) {
            return new Sample(target, 0f, true);
        }
        return new Sample(val, v, false);
    }

    public float target() {
        return target;
    }
}
