package com.ggec.iot.ui.device.scan;

import android.view.animation.Interpolator;

import com.ggec.iot.ui.design.motion.AppMotionSpecs;

/**
 * 扫描卡片动效的唯一参数。
 *
 * <p>时长与曲线统一引用 {@link AppMotionSpecs.Curves}（Material 3 / 鸿蒙光感曲线真源）。</p>
 */
public final class ScanListMotion {

    /** 新卡片出现。Material duration medium1。 */
    public static final int APPEAR_MS = 250;

    /** 排序换位。Material duration medium2。 */
    public static final int MOVE_MS = 300;

    /** 卡片离开。Material duration short4。 */
    public static final int REMOVE_MS = 200;

    /** 出现时自下方移入的距离（dp）。 */
    public static final float APPEAR_OFFSET_DP = 12f;

    public static final Interpolator APPEAR = AppMotionSpecs.Curves.EMPHASIZED_DECELERATE;

    public static final Interpolator MOVE = AppMotionSpecs.Curves.STANDARD;

    public static final Interpolator EXIT = AppMotionSpecs.Curves.EMPHASIZED_ACCELERATE;

    private ScanListMotion() {
    }
}
