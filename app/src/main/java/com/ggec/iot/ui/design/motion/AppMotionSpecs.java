package com.ggec.iot.ui.design.motion;

import android.view.animation.Interpolator;
import android.view.animation.PathInterpolator;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;

/**
 * 全应用统一动效物理曲线、时间尺度与纯计算规则。
 *
 * <p>曲线常量收拢在内部延迟类 {@link Curves}，确保 {@link AppMotionSpecs} 的纯数学与状态判断函数
 * 可直接在 JVM 单元测试中运行而不触发 Android {@link PathInterpolator} 构造。</p>
 */
public final class AppMotionSpecs {

    private AppMotionSpecs() {
    }

    /** 延迟初始化的物理曲线常量集合（Aligned with Material 3 / 鸿蒙光感物理曲线）。 */
    public static final class Curves {

        private Curves() {
        }

        /** 强调减速：入场、展开、回弹落位。 */
        public static final Interpolator EMPHASIZED_DECELERATE =
                new PathInterpolator(0.05f, 0.7f, 0.1f, 1.0f);

        /** 强调加速：退场、收起。 */
        public static final Interpolator EMPHASIZED_ACCELERATE =
                new PathInterpolator(0.3f, 0.0f, 0.8f, 0.15f);

        /** 标准对称：位置重排、边缘圆角/颜色变形。 */
        public static final Interpolator STANDARD =
                new PathInterpolator(0.2f, 0.0f, 0.0f, 1.0f);

        /** 轻柔减速：微按压反馈、轻量渐显。 */
        public static final Interpolator SOFT_DECELERATE =
                new PathInterpolator(0.0f, 0.0f, 0.2f, 1.0f);
    }

    public static float clamp01(float value) {
        if (Float.isNaN(value) || value <= 0f) {
            return 0f;
        }
        return Math.min(1f, value);
    }

    public static float lerp(float start, float end, float fraction) {
        float t = clamp01(fraction);
        return start + (end - start) * t;
    }

    public static int lerpInt(int start, int end, float fraction) {
        return Math.round(lerp(start, end, fraction));
    }

    @ColorInt
    public static int lerpColor(@ColorInt int startColor, @ColorInt int endColor, float fraction) {
        float t = clamp01(fraction);
        int startA = (startColor >>> 24) & 0xFF;
        int startR = (startColor >>> 16) & 0xFF;
        int startG = (startColor >>> 8) & 0xFF;
        int startB = startColor & 0xFF;

        int endA = (endColor >>> 24) & 0xFF;
        int endR = (endColor >>> 16) & 0xFF;
        int endG = (endColor >>> 8) & 0xFF;
        int endB = endColor & 0xFF;

        int a = Math.round(startA + (endA - startA) * t);
        int r = Math.round(startR + (endR - startR) * t);
        int g = Math.round(startG + (endG - startG) * t);
        int b = Math.round(startB + (endB - startB) * t);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    /**
     * 面向表面与描边的渐变色插值：向/从全透明（0x00000000）过渡时保持另一端 RGB 仅衰减 Alpha，
     * 防止插值中段出现灰黑边缘杂色。
     */
    @ColorInt
    public static int lerpSurfaceColor(@ColorInt int startColor,
                                       @ColorInt int endColor,
                                       float fraction) {
        if (startColor == 0 && ((endColor >>> 24) & 0xFF) > 0) {
            startColor = endColor & 0x00FFFFFF;
        } else if (endColor == 0 && ((startColor >>> 24) & 0xFF) > 0) {
            endColor = startColor & 0x00FFFFFF;
        }
        return lerpColor(startColor, endColor, fraction);
    }

    /** 按插值进度缩放外边距，用于在折叠动画中同步收缩占位留白。 */
    public static int scaleMargin(int originalMarginPx, float fraction) {
        if (originalMarginPx == 0) {
            return 0;
        }
        return Math.round(originalMarginPx * clamp01(fraction));
    }

    /** 计算滚动距离对应的页头边缘发丝线/投影进度 [0, 1]。 */
    public static float scrollEdgeFraction(int scrollY, float thresholdPx) {
        if (scrollY <= 0) {
            return 0f;
        }
        if (thresholdPx <= 0f) {
            return 1f;
        }
        return clamp01(scrollY / thresholdPx);
    }

    /** 交错入场延迟（钳位至 {@code maxSteps}，避免长列表中底部元素等待过久）。 */
    public static long staggerDelayMs(int index, long stepMs, int maxSteps) {
        if (index <= 0 || stepMs <= 0L || maxSteps <= 0) {
            return 0L;
        }
        int clampedIndex = Math.min(index, maxSteps);
        return clampedIndex * stepMs;
    }

    /** 按系统动效时长缩放系数解析实际时长（关闭系统动画时返回 0）。 */
    public static long resolveDuration(long baseMs, float durationScale) {
        if (baseMs <= 0L || Float.isNaN(durationScale) || durationScale <= 0f) {
            return 0L;
        }
        return Math.max(1L, Math.round(baseMs * durationScale));
    }

    /** 判断一次容器边界或高度变化是否具备动画前提。 */
    public static boolean shouldAnimateBounds(boolean attached, boolean laidOut,
                                              int oldSizePx, int newSizePx) {
        return attached && laidOut && Math.abs(newSizePx - oldSizePx) >= 1;
    }

    @NonNull
    public static Interpolator standardCurve() {
        return Curves.STANDARD;
    }
}
