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
}
