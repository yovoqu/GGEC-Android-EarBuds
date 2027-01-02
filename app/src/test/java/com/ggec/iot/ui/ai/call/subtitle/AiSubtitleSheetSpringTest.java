package com.ggec.iot.ui.ai.call.subtitle;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * {@link AiSubtitleSheetSpring} 1D 闭式弹簧单测：
 * 验证展开/收起连续初速度承接、收敛稳定性与临界阻尼零过冲。
 */
public final class AiSubtitleSheetSpringTest {

    @Test
    public void expandSpringPreservesVelocityAndSettlesCleanly() {
        AiSubtitleSheetSpring spring = new AiSubtitleSheetSpring(
                0.2f, 1.0f, 1.8f,
                AiSubtitleSheetSpring.SHEET_STIFFNESS,
                AiSubtitleSheetSpring.SHEET_DAMPING_RATIO);

        AiSubtitleSheetSpring.Sample s0 = spring.evaluate(0f);
        assertEquals(0.2f, s0.value(), 0.001f);
        assertEquals(1.8f, s0.velocity(), 0.01f);
        assertFalse(s0.settled());

        AiSubtitleSheetSpring.Sample sEarly = spring.evaluate(0.016f);
        assertTrue(sEarly.value() > 0.2f);

        AiSubtitleSheetSpring.Sample settled = null;
        for (int ms = 16; ms <= 1000; ms += 16) {
            AiSubtitleSheetSpring.Sample s = spring.evaluate(ms / 1000f);
            if (s.settled()) {
                settled = s;
                break;
            }
        }
        assertTrue("Sheet spring must settle within 1s", settled != null);
        assertEquals(1.0f, settled.value(), 0.001f);
        assertEquals(0f, settled.velocity(), 0.001f);
    }

    @Test
    public void criticallyDampedReflowNeverOvershoots() {
        AiSubtitleSheetSpring spring = new AiSubtitleSheetSpring(
                1.0f, 0.0f, 0f,
                AiSubtitleSheetSpring.REFLOW_STIFFNESS,
                AiSubtitleSheetSpring.REFLOW_DAMPING_RATIO);

        float prev = 1.0f;
        for (int ms = 8; ms <= 900; ms += 8) {
            AiSubtitleSheetSpring.Sample s = spring.evaluate(ms / 1000f);
            assertTrue("Critically damped spring must not undershoot below 0", s.value() >= -0.001f);
            assertTrue("Critically damped spring must descend monotonically", s.value() <= prev + 0.001f);
            prev = s.value();
        }
        assertTrue(spring.evaluate(0.9f).settled());
    }
}
