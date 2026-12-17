package com.ggec.iot.ui.design.motion;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;

/**
 * 组件边缘与表面形态快照（不可变描述）。
 *
 * <p>配合 {@link SurfaceEdgeAnimator} 将圆角、描边色/宽、底色、阴影高度与着色在状态切换时做
 * 同频可中断插值，消除状态切换瞬间整卡重建或硬切边框带来的闪烁感。</p>
 */
public final class SurfaceEdgeSpec {

    @ColorInt
    private final int fillColor;
    @ColorInt
    private final int strokeColor;
    private final float strokeWidthPx;
    private final float cornerRadiusPx;
    private final float elevationPx;
    @ColorInt
    private final int spotShadowColor;
    @ColorInt
    private final int ambientShadowColor;
    private final boolean oval;

    private SurfaceEdgeSpec(@ColorInt int fillColor,
                            @ColorInt int strokeColor,
                            float strokeWidthPx,
                            float cornerRadiusPx,
                            float elevationPx,
                            @ColorInt int spotShadowColor,
                            @ColorInt int ambientShadowColor,
                            boolean oval) {
        this.fillColor = fillColor;
        this.strokeColor = strokeColor;
        this.strokeWidthPx = Math.max(0f, strokeWidthPx);
        this.cornerRadiusPx = Math.max(0f, cornerRadiusPx);
        this.elevationPx = Math.max(0f, elevationPx);
        this.spotShadowColor = spotShadowColor;
        this.ambientShadowColor = ambientShadowColor;
        this.oval = oval;
    }

    @NonNull
    public static SurfaceEdgeSpec rounded(@ColorInt int fillColor,
                                          @ColorInt int strokeColor,
                                          float strokeWidthPx,
                                          float cornerRadiusPx,
                                          float elevationPx) {
        return new SurfaceEdgeSpec(fillColor, strokeColor, strokeWidthPx, cornerRadiusPx,
                elevationPx, 0, 0, false);
    }

    @NonNull
    public static SurfaceEdgeSpec oval(@ColorInt int fillColor,
                                       @ColorInt int strokeColor,
                                       float strokeWidthPx,
                                       float elevationPx) {
        return new SurfaceEdgeSpec(fillColor, strokeColor, strokeWidthPx, 0f,
                elevationPx, 0, 0, true);
    }

    @NonNull
    public SurfaceEdgeSpec withShadows(@ColorInt int spotShadowColor,
                                       @ColorInt int ambientShadowColor) {
        return new SurfaceEdgeSpec(fillColor, strokeColor, strokeWidthPx, cornerRadiusPx,
                elevationPx, spotShadowColor, ambientShadowColor, oval);
    }

    @ColorInt
    public int fillColor() {
        return fillColor;
    }

    @ColorInt
    public int strokeColor() {
        return strokeColor;
    }

    public float strokeWidthPx() {
        return strokeWidthPx;
    }

    public float cornerRadiusPx() {
        return cornerRadiusPx;
    }

    public float elevationPx() {
        return elevationPx;
    }

    @ColorInt
    public int spotShadowColor() {
        return spotShadowColor;
    }

    @ColorInt
    public int ambientShadowColor() {
        return ambientShadowColor;
    }

    public boolean oval() {
        return oval;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) {
            return true;
        }
        if (!(o instanceof SurfaceEdgeSpec other)) {
            return false;
        }
        return fillColor == other.fillColor
                && strokeColor == other.strokeColor
                && Float.compare(strokeWidthPx, other.strokeWidthPx) == 0
                && Float.compare(cornerRadiusPx, other.cornerRadiusPx) == 0
                && Float.compare(elevationPx, other.elevationPx) == 0
                && spotShadowColor == other.spotShadowColor
                && ambientShadowColor == other.ambientShadowColor
                && oval == other.oval;
    }

    @Override
    public int hashCode() {
        int result = fillColor;
        result = 31 * result + strokeColor;
        result = 31 * result + Float.floatToIntBits(strokeWidthPx);
        result = 31 * result + Float.floatToIntBits(cornerRadiusPx);
        result = 31 * result + Float.floatToIntBits(elevationPx);
        result = 31 * result + spotShadowColor;
        result = 31 * result + ambientShadowColor;
        result = 31 * result + (oval ? 1 : 0);
        return result;
    }
}
