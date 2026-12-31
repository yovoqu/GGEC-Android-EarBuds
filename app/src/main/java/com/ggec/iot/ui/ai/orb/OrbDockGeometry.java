package com.ggec.iot.ui.ai.orb;

import androidx.annotation.NonNull;

/**
 * 悬浮球自由贴边几何引擎（纯 Java、零 Android 依赖、完全可单测）：
 * <ul>
 *   <li>四边自由贴边（左 / 右 / 上 / 下）坐标双向映射与安全区计算；</li>
 *   <li>拖拽越界阻尼橡皮筋映射（渐近软边界，拒绝生硬撞墙与飞出屏外）；</li>
 *   <li>结合松手惯性速度的 2D 落点投影与最近边吸附判定；</li>
 *   <li>气泡 / 快捷胶囊相对悬浮球的智能防裁切锚点布局（支持四边自动翻转与生长轴心计算）。</li>
 * </ul>
 */
final class OrbDockGeometry {

    /** 停靠边枚举。 */
    enum Edge {
        LEFT,
        RIGHT,
        TOP,
        BOTTOM;

        boolean isHorizontalSide() {
            return this == LEFT || this == RIGHT;
        }
    }

    /** 悬浮球左上角在全屏浮层坐标系中的合法范围。 */
    record Bounds(float minX, float maxX, float minY, float maxY) {
        Bounds {
            if (maxX < minX) {
                float mid = (minX + maxX) * 0.5f;
                minX = mid;
                maxX = mid;
            }
            if (maxY < minY) {
                float mid = (minY + maxY) * 0.5f;
                minY = mid;
                maxY = mid;
            }
        }

        float widthSpan() {
            return Math.max(0f, maxX - minX);
        }

        float heightSpan() {
            return Math.max(0f, maxY - minY);
        }

        float clampX(float x) {
            return clamp(x, minX, maxX);
        }

        float clampY(float y) {
            return clamp(y, minY, maxY);
        }
    }

    /** 2D 浮点坐标。 */
    record Point(float x, float y) {
    }

    /** 吸附目标快照：停靠边、沿边比例 [0, 1] 与目标左上角坐标。 */
    record SnapTarget(@NonNull Edge edge, float fraction, float x, float y) {
    }

    /** 气泡或快捷胶囊在全屏浮层中的定位与生长动画轴心。 */
    record SatelliteLayout(
            float x,
            float y,
            float pivotX,
            float pivotY,
            float enterOffsetX,
            float enterOffsetY,
            boolean alignRight,
            boolean alignCenter) {
    }

    /** 速度惯性投影时间常数（秒）：将松手瞬时速度自然投影至减速后的预期落点。 */
    private static final float VELOCITY_PROJECTION_SEC = 0.16f;
    /** 单轴速度投影最大位移占容器跨度的上限比例，避免极速划屏跨过多条边。 */
    private static final float MAX_PROJECTION_SPAN_RATIO = 0.72f;

    private OrbDockGeometry() {
    }

    /** 计算悬浮球左上角在容器内的合法安全范围。 */
    @NonNull
    static Bounds computeOrbBounds(
            int parentW,
            int parentH,
            int orbW,
            int orbH,
            int insetLeft,
            int insetTop,
            int insetRight,
            int insetBottom,
            float edgeMarginX,
            float edgeMarginY) {
        float minX = insetLeft + edgeMarginX;
        float maxX = parentW - insetRight - edgeMarginX - orbW;
        if (maxX < minX) {
            float centeredX = Math.max(0f, (parentW - orbW) * 0.5f);
            minX = centeredX;
            maxX = centeredX;
        }
        float minY = insetTop + edgeMarginY;
        float maxY = parentH - insetBottom - edgeMarginY - orbH;
        if (maxY < minY) {
            float centeredY = Math.max(0f, (parentH - orbH) * 0.5f);
            minY = centeredY;
            maxY = centeredY;
        }
        return new Bounds(minX, maxX, minY, maxY);
    }

    /** 由持久化停靠信息（停靠边 + 沿边比例）换算当前视口下的精确坐标。 */
    @NonNull
    static Point pointForDock(@NonNull Edge edge, float fraction, @NonNull Bounds bounds) {
        float f = clamp01(fraction);
        return switch (edge) {
            case LEFT -> new Point(bounds.minX(), bounds.minY() + bounds.heightSpan() * f);
            case RIGHT -> new Point(bounds.maxX(), bounds.minY() + bounds.heightSpan() * f);
            case TOP -> new Point(bounds.minX() + bounds.widthSpan() * f, bounds.minY());
            case BOTTOM -> new Point(bounds.minX() + bounds.widthSpan() * f, bounds.maxY());
        };
    }

    /**
     * 渐近橡皮筋越界阻尼：区间内 1:1 绝对跟手，越界后施加柔和弹性阻力并渐近收敛至 {@code maxOverdrag}。
     */
    static float applyRubberBand(float value, float min, float max, float maxOverdrag) {
        if (value >= min && value <= max) {
            return value;
        }
        float limit = Math.max(0f, maxOverdrag);
        if (limit <= 0f) {
            return clamp(value, min, max);
        }
        if (value < min) {
            float excess = min - value;
            float resisted = (float) (limit * (1.0 - Math.exp(-excess / limit)));
            return min - resisted;
        }
        float excess = value - max;
        float resisted = (float) (limit * (1.0 - Math.exp(-excess / limit)));
        return max + resisted;
    }

    /**
     * 根据当前坐标与松手速度计算自由贴边目标（支持左 / 右 / 上 / 下四边任意位置停靠）。
     *
     * <p>通过松手瞬时速度进行短时惯性投影，使轻快甩手能够自然飞向目标边，
     * 慢速松手则就近吸附至四条边中距离最近的边缘位置。</p>
     */
    @NonNull
    static SnapTarget resolveSnapTarget(
            float currentX,
            float currentY,
            float vxPxPerSec,
            float vyPxPerSec,
            @NonNull Bounds bounds) {
        float maxProjX = Math.max(1f, bounds.widthSpan() * MAX_PROJECTION_SPAN_RATIO);
        float maxProjY = Math.max(1f, bounds.heightSpan() * MAX_PROJECTION_SPAN_RATIO);
        float dxProj = clamp(vxPxPerSec * VELOCITY_PROJECTION_SEC, -maxProjX, maxProjX);
        float dyProj = clamp(vyPxPerSec * VELOCITY_PROJECTION_SEC, -maxProjY, maxProjY);

        float projectedX = bounds.clampX(currentX + dxProj);
        float projectedY = bounds.clampY(currentY + dyProj);

        float distLeft = projectedX - bounds.minX();
        float distRight = bounds.maxX() - projectedX;
        float distTop = projectedY - bounds.minY();
        float distBottom = bounds.maxY() - projectedY;

        // 默认同距离时偏好水平侧边（右 > 左 > 上 > 下），符合竖屏单手拇指热区习惯
        Edge bestEdge = Edge.RIGHT;
        float minDist = distRight;
        if (distLeft < minDist) {
            minDist = distLeft;
            bestEdge = Edge.LEFT;
        }
        if (distTop < minDist) {
            minDist = distTop;
            bestEdge = Edge.TOP;
        }
        if (distBottom < minDist) {
            bestEdge = Edge.BOTTOM;
        }

        return switch (bestEdge) {
            case LEFT -> {
                float y = projectedY;
                float frac = bounds.heightSpan() > 0.5f ? (y - bounds.minY()) / bounds.heightSpan() : 0.22f;
                yield new SnapTarget(Edge.LEFT, clamp01(frac), bounds.minX(), y);
            }
            case RIGHT -> {
                float y = projectedY;
                float frac = bounds.heightSpan() > 0.5f ? (y - bounds.minY()) / bounds.heightSpan() : 0.22f;
                yield new SnapTarget(Edge.RIGHT, clamp01(frac), bounds.maxX(), y);
            }
            case TOP -> {
                float x = projectedX;
                float frac = bounds.widthSpan() > 0.5f ? (x - bounds.minX()) / bounds.widthSpan() : 0.5f;
                yield new SnapTarget(Edge.TOP, clamp01(frac), x, bounds.minY());
            }
            case BOTTOM -> {
                float x = projectedX;
                float frac = bounds.widthSpan() > 0.5f ? (x - bounds.minX()) / bounds.widthSpan() : 0.5f;
                yield new SnapTarget(Edge.BOTTOM, clamp01(frac), x, bounds.maxY());
            }
        };
    }

    /**
     * 计算气泡 / 快捷胶囊相对悬浮球的无裁切布局位置与展开动画轴心。
     *
     * <p>停靠左/右时在球体水平内侧展开并垂直居中对齐球心；停靠上/下时在球体垂直内侧展开并水平对齐球心；
     * 所有方向均严格钳位至可视安全区内，绝不裁切出屏。</p>
     */
    @NonNull
    static SatelliteLayout computeSatelliteLayout(
            float orbX,
            float orbY,
            float orbW,
            float orbH,
            float satW,
            float satH,
            @NonNull Edge dockEdge,
            float gapPx,
            float slideOffsetPx,
            float safeLeft,
            float safeTop,
            float safeRight,
            float safeBottom) {
        float orbCx = orbX + orbW * 0.5f;
        float orbCy = orbY + orbH * 0.5f;
        float maxSatX = Math.max(safeLeft, safeRight - satW);
        float maxSatY = Math.max(safeTop, safeBottom - satH);

        return switch (dockEdge) {
            case LEFT -> {
                float x = clamp(orbX + orbW + gapPx, safeLeft, maxSatX);
                float y = clamp(orbCy - satH * 0.5f, safeTop, maxSatY);
                float pivotY = clamp(orbCy - y, 0f, satH);
                yield new SatelliteLayout(x, y, 0f, pivotY, -slideOffsetPx, 0f, false, false);
            }
            case RIGHT -> {
                float x = clamp(orbX - gapPx - satW, safeLeft, maxSatX);
                float y = clamp(orbCy - satH * 0.5f, safeTop, maxSatY);
                float pivotY = clamp(orbCy - y, 0f, satH);
                yield new SatelliteLayout(x, y, satW, pivotY, slideOffsetPx, 0f, true, false);
            }
            case TOP -> {
                float x = clamp(orbCx - satW * 0.5f, safeLeft, maxSatX);
                float y = clamp(orbY + orbH + gapPx, safeTop, maxSatY);
                float pivotX = clamp(orbCx - x, 0f, satW);
                float midX = (safeLeft + safeRight) * 0.5f;
                boolean nearCenter = Math.abs(orbCx - midX) < (safeRight - safeLeft) * 0.16f;
                yield new SatelliteLayout(x, y, pivotX, 0f, 0f, -slideOffsetPx, orbCx >= midX, nearCenter);
            }
            case BOTTOM -> {
                float x = clamp(orbCx - satW * 0.5f, safeLeft, maxSatX);
                float y = clamp(orbY - gapPx - satH, safeTop, maxSatY);
                float pivotX = clamp(orbCx - x, 0f, satW);
                float midX = (safeLeft + safeRight) * 0.5f;
                boolean nearCenter = Math.abs(orbCx - midX) < (safeRight - safeLeft) * 0.16f;
                yield new SatelliteLayout(x, y, pivotX, satH, 0f, slideOffsetPx, orbCx >= midX, nearCenter);
            }
        };
    }

    static float clamp(float value, float min, float max) {
        if (Float.isNaN(value)) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }

    static float clamp01(float value) {
        return clamp(value, 0f, 1f);
    }
}
