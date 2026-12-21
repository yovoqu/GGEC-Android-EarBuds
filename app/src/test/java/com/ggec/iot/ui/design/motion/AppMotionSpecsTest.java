package com.ggec.iot.ui.design.motion;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/** 底层动效纯数学与边界规则测试（无 Android 框架依赖）。 */
public final class AppMotionSpecsTest {

    @Test
    public void clamp01_boundsInputsIncludingNaN() {
        assertEquals(0f, AppMotionSpecs.clamp01(-0.5f), 0.0001f);
        assertEquals(0f, AppMotionSpecs.clamp01(0f), 0.0001f);
        assertEquals(0.42f, AppMotionSpecs.clamp01(0.42f), 0.0001f);
        assertEquals(1f, AppMotionSpecs.clamp01(1f), 0.0001f);
        assertEquals(1f, AppMotionSpecs.clamp01(2.5f), 0.0001f);
        assertEquals(0f, AppMotionSpecs.clamp01(Float.NaN), 0.0001f);
    }

    @Test
    public void lerp_and_lerpInt_interpolateWithinClampedFraction() {
        assertEquals(10f, AppMotionSpecs.lerp(10f, 30f, -1f), 0.0001f);
        assertEquals(20f, AppMotionSpecs.lerp(10f, 30f, 0.5f), 0.0001f);
        assertEquals(30f, AppMotionSpecs.lerp(10f, 30f, 2f), 0.0001f);

        assertEquals(0, AppMotionSpecs.lerpInt(0, 100, 0f));
        assertEquals(50, AppMotionSpecs.lerpInt(0, 100, 0.5f));
        assertEquals(100, AppMotionSpecs.lerpInt(0, 100, 1.5f));
    }

    @Test
    public void lerpColor_interpolatesChannelsAndAlpha() {
        int start = 0x00102030;
        int end = 0xFF304050;
        assertEquals(start, AppMotionSpecs.lerpColor(start, end, 0f));
        assertEquals(end, AppMotionSpecs.lerpColor(start, end, 1f));
        int mid = AppMotionSpecs.lerpColor(start, end, 0.5f);
        assertEquals(0x80, (mid >>> 24) & 0xFF);
        assertEquals(0x20, (mid >>> 16) & 0xFF);
        assertEquals(0x30, (mid >>> 8) & 0xFF);
        assertEquals(0x40, mid & 0xFF);
    }

    @Test
    public void scrollEdgeFraction_handlesZeroNegativeAndThreshold() {
        assertEquals(0f, AppMotionSpecs.scrollEdgeFraction(-10, 36f), 0.0001f);
        assertEquals(0f, AppMotionSpecs.scrollEdgeFraction(0, 36f), 0.0001f);
        assertEquals(0.5f, AppMotionSpecs.scrollEdgeFraction(18, 36f), 0.0001f);
        assertEquals(1f, AppMotionSpecs.scrollEdgeFraction(72, 36f), 0.0001f);
        assertEquals(1f, AppMotionSpecs.scrollEdgeFraction(5, 0f), 0.0001f);
        assertEquals(0f, AppMotionSpecs.scrollEdgeFraction(0, 0f), 0.0001f);
    }

    @Test
    public void staggerDelayMs_clampsAtMaxStepsAndIgnoresInvalid() {
        assertEquals(0L, AppMotionSpecs.staggerDelayMs(-1, 50L, 6));
        assertEquals(0L, AppMotionSpecs.staggerDelayMs(0, 50L, 6));
        assertEquals(150L, AppMotionSpecs.staggerDelayMs(3, 50L, 6));
        assertEquals(300L, AppMotionSpecs.staggerDelayMs(20, 50L, 6));
        assertEquals(0L, AppMotionSpecs.staggerDelayMs(2, 0L, 6));
        assertEquals(0L, AppMotionSpecs.staggerDelayMs(2, 50L, 0));
    }

    @Test
    public void resolveDuration_respectsAnimatorScaleAndZeroDisable() {
        assertEquals(0L, AppMotionSpecs.resolveDuration(260L, 0f));
        assertEquals(0L, AppMotionSpecs.resolveDuration(260L, -1f));
        assertEquals(0L, AppMotionSpecs.resolveDuration(260L, Float.NaN));
        assertEquals(0L, AppMotionSpecs.resolveDuration(0L, 1f));
        assertEquals(130L, AppMotionSpecs.resolveDuration(260L, 0.5f));
        assertEquals(260L, AppMotionSpecs.resolveDuration(260L, 1f));
        assertEquals(1L, AppMotionSpecs.resolveDuration(1L, 0.1f));
    }

    @Test
    public void shouldAnimateBounds_requiresAttachedLaidOutAndSizeDelta() {
        assertFalse(AppMotionSpecs.shouldAnimateBounds(false, true, 0, 100));
        assertFalse(AppMotionSpecs.shouldAnimateBounds(true, false, 0, 100));
        assertFalse(AppMotionSpecs.shouldAnimateBounds(true, true, 100, 100));
        assertTrue(AppMotionSpecs.shouldAnimateBounds(true, true, 100, 101));
        assertTrue(AppMotionSpecs.shouldAnimateBounds(true, true, 120, 0));
    }

    @Test
    public void lerpSurfaceColor_preservesRgbWhenTransitioningFromOrToTransparent() {
        int opaqueRed = 0xFFFF0000;
        int midFromTransparent = AppMotionSpecs.lerpSurfaceColor(0, opaqueRed, 0.5f);
        assertEquals(0x80, (midFromTransparent >>> 24) & 0xFF);
        assertEquals(0xFF, (midFromTransparent >>> 16) & 0xFF);
        assertEquals(0x00, (midFromTransparent >>> 8) & 0xFF);
        assertEquals(0x00, midFromTransparent & 0xFF);

        int midToTransparent = AppMotionSpecs.lerpSurfaceColor(opaqueRed, 0, 0.5f);
        assertEquals(0x80, (midToTransparent >>> 24) & 0xFF);
        assertEquals(0xFF, (midToTransparent >>> 16) & 0xFF);
        assertEquals(0x00, (midToTransparent >>> 8) & 0xFF);
        assertEquals(0x00, midToTransparent & 0xFF);

        assertEquals(0, AppMotionSpecs.lerpSurfaceColor(0, 0, 0.5f));
        assertEquals(
                AppMotionSpecs.lerpColor(0x80102030, 0xFF304050, 0.5f),
                AppMotionSpecs.lerpSurfaceColor(0x80102030, 0xFF304050, 0.5f));
    }

    @Test
    public void scaleMargin_clampsFractionAndHandlesZeroMargin() {
        assertEquals(0, AppMotionSpecs.scaleMargin(0, 0.5f));
        assertEquals(0, AppMotionSpecs.scaleMargin(24, -0.5f));
        assertEquals(12, AppMotionSpecs.scaleMargin(24, 0.5f));
        assertEquals(24, AppMotionSpecs.scaleMargin(24, 1.5f));
        assertEquals(0, AppMotionSpecs.scaleMargin(24, Float.NaN));
    }
}
