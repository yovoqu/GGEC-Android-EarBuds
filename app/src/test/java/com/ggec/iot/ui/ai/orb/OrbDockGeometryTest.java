package com.ggec.iot.ui.ai.orb;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * {@link OrbDockGeometry} 纯几何单测：
 * 验证四边自由贴边、惯性速度甩手吸附、渐近橡皮筋阻力、持久化坐标双向映射及气泡/胶囊防裁切锚点布局。
 */
public final class OrbDockGeometryTest {

    // 模拟 1080×2400 手机竖屏（orb=204px，状态栏 120px，导航栏 140px，边距 6/18px）
    private static final OrbDockGeometry.Bounds PHONE_BOUNDS =
            OrbDockGeometry.computeOrbBounds(1080, 2400, 204, 204, 0, 120, 0, 140, 6f, 18f);

    @Test
    public void snapsFreelyToNearestOfAllFourEdges() {
        // 靠近右侧任意高度
        OrbDockGeometry.SnapTarget right = OrbDockGeometry.resolveSnapTarget(740f, 920f, 0f, 0f, PHONE_BOUNDS);
        assertEquals(OrbDockGeometry.Edge.RIGHT, right.edge());
        assertEquals(PHONE_BOUNDS.maxX(), right.x(), 0.01f);
        assertEquals(920f, right.y(), 0.01f);

        // 靠近左侧任意高度
        OrbDockGeometry.SnapTarget left = OrbDockGeometry.resolveSnapTarget(120f, 1450f, 0f, 0f, PHONE_BOUNDS);
        assertEquals(OrbDockGeometry.Edge.LEFT, left.edge());
        assertEquals(PHONE_BOUNDS.minX(), left.x(), 0.01f);
        assertEquals(1450f, left.y(), 0.01f);

        // 靠近顶部中间区域
        OrbDockGeometry.SnapTarget top = OrbDockGeometry.resolveSnapTarget(430f, 180f, 0f, 0f, PHONE_BOUNDS);
        assertEquals(OrbDockGeometry.Edge.TOP, top.edge());
        assertEquals(430f, top.x(), 0.01f);
        assertEquals(PHONE_BOUNDS.minY(), top.y(), 0.01f);

        // 靠近底部中间区域
        OrbDockGeometry.SnapTarget bottom = OrbDockGeometry.resolveSnapTarget(450f, 1980f, 0f, 0f, PHONE_BOUNDS);
        assertEquals(OrbDockGeometry.Edge.BOTTOM, bottom.edge());
        assertEquals(450f, bottom.x(), 0.01f);
        assertEquals(PHONE_BOUNDS.maxY(), bottom.y(), 0.01f);
    }

    @Test
    public void horizontalFlingProjectsAcrossCenterToOppositeEdge() {
        // 球尚在右半屏（x=620），但用户向左快速甩手 -> 应自然贴向左边而非弹回右边
        OrbDockGeometry.SnapTarget flungLeft = OrbDockGeometry.resolveSnapTarget(
                620f, 800f, -2600f, 0f, PHONE_BOUNDS);
        assertEquals(OrbDockGeometry.Edge.LEFT, flungLeft.edge());
        assertEquals(PHONE_BOUNDS.minX(), flungLeft.x(), 0.01f);

        // 球尚在左半屏（x=240），但用户向右快速甩手 -> 应贴向右边
        OrbDockGeometry.SnapTarget flungRight = OrbDockGeometry.resolveSnapTarget(
                240f, 800f, 2600f, 0f, PHONE_BOUNDS);
        assertEquals(OrbDockGeometry.Edge.RIGHT, flungRight.edge());
        assertEquals(PHONE_BOUNDS.maxX(), flungRight.x(), 0.01f);
    }

    @Test
    public void dockFractionRoundTripsAccuratelyAcrossAllEdges() {
        for (OrbDockGeometry.Edge edge : OrbDockGeometry.Edge.values()) {
            float[] fractions = {0f, 0.22f, 0.5f, 0.83f, 1f};
            for (float f : fractions) {
                OrbDockGeometry.Point p = OrbDockGeometry.pointForDock(edge, f, PHONE_BOUNDS);
                assertTrue(p.x() >= PHONE_BOUNDS.minX() - 0.01f && p.x() <= PHONE_BOUNDS.maxX() + 0.01f);
                assertTrue(p.y() >= PHONE_BOUNDS.minY() - 0.01f && p.y() <= PHONE_BOUNDS.maxY() + 0.01f);
                switch (edge) {
                    case LEFT -> assertEquals(PHONE_BOUNDS.minX(), p.x(), 0.01f);
                    case RIGHT -> assertEquals(PHONE_BOUNDS.maxX(), p.x(), 0.01f);
                    case TOP -> assertEquals(PHONE_BOUNDS.minY(), p.y(), 0.01f);
                    case BOTTOM -> assertEquals(PHONE_BOUNDS.maxY(), p.y(), 0.01f);
                }
            }
        }
    }

    @Test
    public void rubberBandIsLinearInsideAndAsymptoticOutsideBounds() {
        float maxOver = 84f;
        // 合法区间内 1:1 绝对跟手
        assertEquals(400f, OrbDockGeometry.applyRubberBand(400f, 10f, 870f, maxOver), 0.001f);
        assertEquals(10f, OrbDockGeometry.applyRubberBand(10f, 10f, 870f, maxOver), 0.001f);
        assertEquals(870f, OrbDockGeometry.applyRubberBand(870f, 10f, 870f, maxOver), 0.001f);

        // 越过左边界：受阻且严格大于 min - maxOver
        float slightOverLeft = OrbDockGeometry.applyRubberBand(-30f, 10f, 870f, maxOver);
        float hugeOverLeft = OrbDockGeometry.applyRubberBand(-2000f, 10f, 870f, maxOver);
        assertTrue(slightOverLeft < 10f);
        assertTrue(hugeOverLeft < slightOverLeft);
        assertTrue(hugeOverLeft >= 10f - maxOver - 0.01f);

        // 越过右边界：受阻且严格小于 max + maxOver
        float slightOverRight = OrbDockGeometry.applyRubberBand(920f, 10f, 870f, maxOver);
        float hugeOverRight = OrbDockGeometry.applyRubberBand(5000f, 10f, 870f, maxOver);
        assertTrue(slightOverRight > 870f);
        assertTrue(hugeOverRight > slightOverRight);
        assertTrue(hugeOverRight <= 870f + maxOver + 0.01f);
    }

    @Test
    public void satelliteLayoutClampsInsideViewportAndAnchorsPivotToOrbEdge() {
        float orbW = 204f;
        float orbH = 204f;
        float satW = 620f;
        float satH = 240f;
        float safeL = 30f;
        float safeT = 150f;
        float safeR = 1050f;
        float safeB = 2230f;

        // 右边顶角停靠：气泡在左侧展开，Y 钳位在 safeT 内，pivotX 在气泡右缘
        OrbDockGeometry.SatelliteLayout rightTop = OrbDockGeometry.computeSatelliteLayout(
                870f, 138f, orbW, orbH, satW, satH, OrbDockGeometry.Edge.RIGHT,
                12f, 30f, safeL, safeT, safeR, safeB);
        assertEquals(870f - 12f - satW, rightTop.x(), 0.01f);
        assertEquals(safeT, rightTop.y(), 0.01f);
        assertEquals(satW, rightTop.pivotX(), 0.01f);
        assertTrue(rightTop.alignRight());
        assertFalse(rightTop.alignCenter());

        // 左边底角停靠：气泡在右侧展开，Y 不溢出 safeB，pivotX 在气泡左缘
        OrbDockGeometry.SatelliteLayout leftBottom = OrbDockGeometry.computeSatelliteLayout(
                6f, 2038f, orbW, orbH, satW, satH, OrbDockGeometry.Edge.LEFT,
                12f, 30f, safeL, safeT, safeR, safeB);
        assertEquals(6f + orbW + 12f, leftBottom.x(), 0.01f);
        assertEquals(safeB - satH, leftBottom.y(), 0.01f);
        assertEquals(0f, leftBottom.pivotX(), 0.01f);
        assertFalse(leftBottom.alignRight());

        // 顶部居中停靠：气泡在下方展开，pivotY 在气泡顶缘
        OrbDockGeometry.SatelliteLayout topMid = OrbDockGeometry.computeSatelliteLayout(
                438f, 138f, orbW, orbH, satW, satH, OrbDockGeometry.Edge.TOP,
                12f, 30f, safeL, safeT, safeR, safeB);
        assertEquals(138f + orbH + 12f, topMid.y(), 0.01f);
        assertEquals(0f, topMid.pivotY(), 0.01f);
        assertTrue(topMid.x() >= safeL && topMid.x() + satW <= safeR + 0.01f);
        assertTrue(topMid.alignCenter());

        // 底部停靠：气泡在上方展开，pivotY 在气泡底缘
        OrbDockGeometry.SatelliteLayout bottomMid = OrbDockGeometry.computeSatelliteLayout(
                438f, 2038f, orbW, orbH, satW, satH, OrbDockGeometry.Edge.BOTTOM,
                12f, 30f, safeL, safeT, safeR, safeB);
        assertEquals(2038f - 12f - satH, bottomMid.y(), 0.01f);
        assertEquals(satH, bottomMid.pivotY(), 0.01f);
        assertTrue(bottomMid.x() >= safeL && bottomMid.x() + satW <= safeR + 0.01f);
    }
}
