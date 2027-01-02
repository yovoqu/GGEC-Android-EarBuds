package com.ggec.iot.ui.ai.call.subtitle;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public final class AiSubtitleLayoutMathTest {

    @Test
    public void expandedSubtitleHeightFillsSpaceBelowShrunkenOrb() {
        int stageHeight = 1600;
        int expandedOrb = 336;
        int topGap = 24;
        int orbToSubGap = 36;
        int bottomMargin = 48;
        int minExpanded = 840;

        int expandedH = AiSubtitleLayoutMath.computeExpandedSubtitleHeightPx(
                stageHeight, expandedOrb, topGap, orbToSubGap, bottomMargin, minExpanded);

        assertEquals(1600 - 336 - 24 - 36 - 48, expandedH);
        assertTrue(expandedH > minExpanded);
    }

    @Test
    public void expandedSubtitleHeightClampsSafelyOnCompactStage() {
        int expandedH = AiSubtitleLayoutMath.computeExpandedSubtitleHeightPx(
                700, 300, 20, 30, 40, 600);
        assertEquals(600, expandedH);

        int tinyStageH = AiSubtitleLayoutMath.computeExpandedSubtitleHeightPx(
                400, 300, 20, 30, 40, 600);
        assertEquals(360, tinyStageH);
    }

    @Test
    public void orbScaleShrinksProportionallyWhenExpandedAndRestoresWhenHidden() {
        float orbLayoutPx = 720f;
        float expandedOrbPx = 336f;

        float hiddenScale = AiSubtitleLayoutMath.computeOrbTargetScale(
                orbLayoutPx, expandedOrbPx, 800f, 36f, 0f, 0f);
        assertEquals(1f, hiddenScale, 0.001f);

        float collapsedScale = AiSubtitleLayoutMath.computeOrbTargetScale(
                orbLayoutPx, expandedOrbPx, 800f, 36f, 1f, 0f);
        assertEquals(1f, collapsedScale, 0.001f);

        float expandedScale = AiSubtitleLayoutMath.computeOrbTargetScale(
                orbLayoutPx, expandedOrbPx, 800f, 36f, 1f, 1f);
        assertEquals(336f / 720f, expandedScale, 0.001f);

        float midScale = AiSubtitleLayoutMath.computeOrbTargetScale(
                orbLayoutPx, expandedOrbPx, 800f, 36f, 1f, 0.5f);
        assertTrue(midScale < collapsedScale && midScale > expandedScale);
    }

    @Test
    public void orbScaleSafelyShrinksOnShortScreenWhenCollapsedSubtitleVisible() {
        float scale = AiSubtitleLayoutMath.computeOrbTargetScale(
                720f, 336f, 540f, 36f, 1f, 0f);
        assertEquals((540f - 36f) / 720f, scale, 0.001f);
    }

    @Test
    public void orbCenterMovesUpSmoothlyWithoutInvadingHeaderOrSubtitle() {
        float layoutCenterY = 900f;
        float stageTopY = 200f;
        float subtitleTopY = 580f;
        float orbVisualSize = 336f;

        float hiddenY = AiSubtitleLayoutMath.computeOrbTargetCenterY(
                layoutCenterY, stageTopY, subtitleTopY, orbVisualSize, 0f, 0f);
        assertEquals(layoutCenterY, hiddenY, 0.001f);

        float expandedY = AiSubtitleLayoutMath.computeOrbTargetCenterY(
                layoutCenterY, stageTopY, subtitleTopY, orbVisualSize, 1f, 1f);
        assertTrue(expandedY - orbVisualSize * 0.5f >= stageTopY - 0.01f);
        assertTrue(expandedY + orbVisualSize * 0.5f <= subtitleTopY + 0.01f);
        assertEquals((stageTopY + subtitleTopY) * 0.5f, expandedY, 0.01f);
    }

    @Test
    public void widthMarginCornerRadiusAndChevronRotationInterpolateCleanly() {
        assertEquals(60, AiSubtitleLayoutMath.computeHorizontalMarginPx(60, 24, 0f));
        assertEquals(24, AiSubtitleLayoutMath.computeHorizontalMarginPx(60, 24, 1f));
        assertEquals(42, AiSubtitleLayoutMath.computeHorizontalMarginPx(60, 24, 0.5f));

        assertEquals(24f, AiSubtitleLayoutMath.computeCornerRadiusDp(0f), 0.001f);
        assertEquals(20f, AiSubtitleLayoutMath.computeCornerRadiusDp(1f), 0.001f);

        assertEquals(180f, AiSubtitleLayoutMath.computeChevronRotation(0f), 0.001f);
        assertEquals(90f, AiSubtitleLayoutMath.computeChevronRotation(0.5f), 0.001f);
        assertEquals(0f, AiSubtitleLayoutMath.computeChevronRotation(1f), 0.001f);

        assertEquals(1f, AiSubtitleLayoutMath.computeAmbientTargetScale(0f, 1f), 0.001f);
        assertEquals(AiSubtitleLayoutMath.EXPANDED_AMBIENT_SCALE,
                AiSubtitleLayoutMath.computeAmbientTargetScale(1f, 1f), 0.001f);

        // 收起态与展开态的外边距+内边距之和严格相等，确保零文本折行刷新
        assertEquals(
                AiSubtitleLayoutMath.COLLAPSED_HORIZONTAL_MARGIN_DP + AiSubtitleLayoutMath.COLLAPSED_INNER_PADDING_DP,
                AiSubtitleLayoutMath.EXPANDED_HORIZONTAL_MARGIN_DP + AiSubtitleLayoutMath.EXPANDED_INNER_PADDING_DP,
                0.001f);
    }

    @Test
    public void sheetFrameEvaluatesContinuouslyAndRubberBandsAtEdges() {
        int collapsedH = 600;
        int expandedH = 1400;
        float maxSide = 36f;

        AiSubtitleLayoutMath.SheetFrame f0 = AiSubtitleLayoutMath.evaluateSheetFrame(
                0f, collapsedH, expandedH, maxSide);
        assertEquals(0f, f0.expandProgress(), 0.001f);
        assertEquals(600f, f0.visibleHeightPx(), 0.5f);
        assertEquals(800f, f0.topInsetPx(), 0.5f);
        assertEquals(36f, f0.sideInsetPx(), 0.01f);
        assertEquals(180f, f0.chevronRotationDeg(), 0.01f);
        assertEquals(0f, f0.contentParallaxY(), 0.001f);

        AiSubtitleLayoutMath.SheetFrame f1 = AiSubtitleLayoutMath.evaluateSheetFrame(
                1f, collapsedH, expandedH, maxSide);
        assertEquals(1f, f1.expandProgress(), 0.001f);
        assertEquals(1400f, f1.visibleHeightPx(), 0.5f);
        assertEquals(0f, f1.topInsetPx(), 0.01f);
        assertEquals(0f, f1.sideInsetPx(), 0.01f);
        assertEquals(0f, f1.chevronRotationDeg(), 0.01f);
        assertEquals(0f, f1.contentParallaxY(), 0.001f);
        assertTrue(f1.headerDividerAlpha() > f0.headerDividerAlpha());

        // 中段：连续过渡且内容保持绝对静止（0px 视差，杜绝上下抖动）
        AiSubtitleLayoutMath.SheetFrame fMid = AiSubtitleLayoutMath.evaluateSheetFrame(
                0.5f, collapsedH, expandedH, maxSide);
        assertEquals(1000f, fMid.visibleHeightPx(), 0.5f);
        assertEquals(400f, fMid.topInsetPx(), 0.5f);
        assertEquals(18f, fMid.sideInsetPx(), 0.01f);
        assertEquals(0f, fMid.contentParallaxY(), 0.001f);

        // 越界橡皮筋阻力：渐近收敛而不发散
        float overHigh = AiSubtitleLayoutMath.applyProgressRubberBand(3.0f, 0.05f);
        assertTrue(overHigh > 1.0f && overHigh <= 1.0501f);
        float overLow = AiSubtitleLayoutMath.applyProgressRubberBand(-3.0f, 0.05f);
        assertTrue(overLow < 0.0f && overLow >= -0.0501f);
    }

    @Test
    public void dragTargetRespectsFlingVelocityAndPositionProjection() {
        // 慢速拖动按过半判定
        assertTrue(AiSubtitleLayoutMath.resolveDragTargetExpanded(0.55f, 0f));
        assertTrue(!AiSubtitleLayoutMath.resolveDragTargetExpanded(0.45f, 0f));

        // 即使刚拉起 25%，快速上甩（+2.0/s）立即判定为展开
        assertTrue(AiSubtitleLayoutMath.resolveDragTargetExpanded(0.25f, 2.0f));
        // 即使在 80% 位置，快速下甩（-2.0/s）立即判定为收起
        assertTrue(!AiSubtitleLayoutMath.resolveDragTargetExpanded(0.80f, -2.0f));
    }
}
