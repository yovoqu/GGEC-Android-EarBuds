package com.ggec.iot.ui.ai.orb;

import androidx.annotation.NonNull;

/**
 * 2D 解析弹簧物理求解器（纯 Java、零 Android 依赖、帧率无关精确解）：
 * <ul>
 *   <li>直接求解阻尼谐振子闭式解析方程，在 60Hz / 90Hz / 120Hz 或掉帧场景下轨迹完全一致、永不发散；</li>
 *   <li>完整保留用户松手瞬时二维初速度 {@code (vx, vy)}，实现从拇指拖拽到抛物线贴边回弹的零断点衔接；</li>
 *   <li>同时输出每一帧的位置与瞬时速度，可直接驱动球体倾斜、视线跟随与贴边微挤压反馈。</li>
 * </ul>
 */
final class OrbSpring2D {

    /** 单轴静态状态快照。 */
    record Sample(float x, float y, float vx, float vy, boolean settled) {
    }

    private static final float POS_EPSILON_PX = 0.35f;
    private static final float VEL_EPSILON_PX_PER_SEC = 10f;
    private static final float MAX_DURATION_SEC = 1.4f;

    /** 自由贴边吸附默认弹簧：轻度欠阻尼（轻微丝滑过冲后稳稳落位，仿生高质感）。 */
    static final float SNAP_STIFFNESS = 340f;
    static final float SNAP_DAMPING_RATIO = 0.80f;

    /** 视口/软键盘避让重排弹簧：临界阻尼（顺滑零过冲，克制不抢戏）。 */
    static final float REFLOW_STIFFNESS = 280f;
    static final float REFLOW_DAMPING_RATIO = 1.0f;

    private final AxisSpring axisX;
    private final AxisSpring axisY;

    OrbSpring2D(
            float startX,
            float startY,
            float targetX,
            float targetY,
            float initialVx,
            float initialVy,
            float stiffness,
            float dampingRatio) {
        this.axisX = new AxisSpring(startX, targetX, initialVx, stiffness, dampingRatio);
        this.axisY = new AxisSpring(startY, targetY, initialVy, stiffness, dampingRatio);
    }

    @NonNull
    Sample evaluate(float elapsedSec) {
        float t = Math.max(0f, elapsedSec);
        if (t >= MAX_DURATION_SEC) {
            return new Sample(axisX.target, axisY.target, 0f, 0f, true);
        }
        double[] sx = axisX.evaluate(t);
        double[] sy = axisY.evaluate(t);
        float x = (float) sx[0];
        float vx = (float) sx[1];
        float y = (float) sy[0];
        float vy = (float) sy[1];
        boolean settled = Math.abs(x - axisX.target) <= POS_EPSILON_PX
                && Math.abs(y - axisY.target) <= POS_EPSILON_PX
                && Math.abs(vx) <= VEL_EPSILON_PX_PER_SEC
                && Math.abs(vy) <= VEL_EPSILON_PX_PER_SEC;
        if (settled) {
            return new Sample(axisX.target, axisY.target, 0f, 0f, true);
        }
        return new Sample(x, y, vx, vy, false);
    }

    float targetX() {
        return axisX.target;
    }

    float targetY() {
        return axisY.target;
    }

    private static final class AxisSpring {
        final float target;
        final double y0;
        final double v0;
        final double omega0;
        final double zeta;
        final double omegaD;
        final double c1;
        final double c2;
        final double r1;
        final double r2;

        AxisSpring(float start, float target, float initialVel, float stiffness, float dampingRatio) {
            this.target = target;
            this.y0 = start - target;
            this.v0 = initialVel;
            this.omega0 = Math.sqrt(Math.max(1.0, stiffness));
            this.zeta = Math.max(0.05, dampingRatio);
            if (zeta < 0.9999) {
                // 欠阻尼：y(t) = e^(-zeta*w0*t) * (c1*cos(wd*t) + c2*sin(wd*t))
                this.omegaD = omega0 * Math.sqrt(1.0 - zeta * zeta);
                this.c1 = y0;
                this.c2 = (zeta * omega0 * y0 + v0) / omegaD;
                this.r1 = 0.0;
                this.r2 = 0.0;
            } else if (zeta > 1.0001) {
                // 过阻尼：y(t) = c1*e^(r1*t) + c2*e^(r2*t)
                double root = omega0 * Math.sqrt(zeta * zeta - 1.0);
                this.r1 = -zeta * omega0 + root;
                this.r2 = -zeta * omega0 - root;
                this.c1 = (v0 - r2 * y0) / (r1 - r2);
                this.c2 = y0 - c1;
                this.omegaD = 0.0;
            } else {
                // 临界阻尼：y(t) = e^(-w0*t) * (c1 + c2*t)
                this.omegaD = 0.0;
                this.c1 = y0;
                this.c2 = v0 + omega0 * y0;
                this.r1 = 0.0;
                this.r2 = 0.0;
            }
        }

        double[] evaluate(double t) {
            if (Math.abs(y0) <= POS_EPSILON_PX && Math.abs(v0) <= VEL_EPSILON_PX_PER_SEC) {
                return new double[]{target, 0.0};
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
            return new double[]{target + disp, vel};
        }
    }
}
