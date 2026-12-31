package com.ggec.iot.ui.ai.orb;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * {@link OrbSpring2D} 2D 闭式解析弹簧物理求解器单测：
 * 验证起点/初速度连续性、欠阻尼回弹收敛性、临界阻尼零过冲特性与零位移稳态。
 */
public final class OrbSpring2DTest {

    @Test
    public void underdampedSnapPreservesInitialVelocityAndSettlesAtTarget() {
        OrbSpring2D spring = new OrbSpring2D(
                300f, 600f,
                870f, 920f,
                1400f, -2200f,
                OrbSpring2D.SNAP_STIFFNESS,
                OrbSpring2D.SNAP_DAMPING_RATIO);

        OrbSpring2D.Sample t0 = spring.evaluate(0f);
        assertEquals(300f, t0.x(), 0.05f);
        assertEquals(600f, t0.y(), 0.05f);
        assertEquals(1400f, t0.vx(), 0.5f);
        assertEquals(-2200f, t0.vy(), 0.5f);
        assertFalse(t0.settled());

        // 初段沿初速度方向平滑推进（高速负 Y 甩手会先顺势微上扬再划弧线落向目标 920）
        OrbSpring2D.Sample tEarly = spring.evaluate(0.016f);
        assertTrue(tEarly.x() > 300f);
        assertTrue(tEarly.y() < 600f);

        // 在合理时间内精确收敛至目标点
        OrbSpring2D.Sample settled = null;
        for (int ms = 16; ms <= 1200; ms += 16) {
            OrbSpring2D.Sample s = spring.evaluate(ms / 1000f);
            if (s.settled()) {
                settled = s;
                break;
            }
        }
        assertTrue("Underdamped snap spring should settle within 1.2s", settled != null);
        assertEquals(870f, settled.x(), 0.01f);
        assertEquals(920f, settled.y(), 0.01f);
        assertEquals(0f, settled.vx(), 0.01f);
        assertEquals(0f, settled.vy(), 0.01f);
    }

    @Test
    public void criticallyDampedReflowNeverOvershootsTarget() {
        OrbSpring2D reflow = new OrbSpring2D(
                870f, 1600f,
                870f, 1100f,
                0f, 0f,
                OrbSpring2D.REFLOW_STIFFNESS,
                OrbSpring2D.REFLOW_DAMPING_RATIO);

        float prevY = 1600f;
        for (int ms = 8; ms <= 1000; ms += 8) {
            OrbSpring2D.Sample s = reflow.evaluate(ms / 1000f);
            assertEquals(870f, s.x(), 0.01f);
            assertTrue("Critically damped spring must not overshoot below target", s.y() >= 1100f - 0.01f);
            assertTrue("Critically damped spring must descend monotonically", s.y() <= prevY + 0.01f);
            prevY = s.y();
        }
        assertTrue(reflow.evaluate(1.0f).settled());
    }

    @Test
    public void zeroDisplacementAndZeroVelocitySettlesImmediately() {
        OrbSpring2D stationary = new OrbSpring2D(
                100f, 200f,
                100f, 200f,
                0f, 0f,
                OrbSpring2D.SNAP_STIFFNESS,
                OrbSpring2D.SNAP_DAMPING_RATIO);

        OrbSpring2D.Sample s = stationary.evaluate(0f);
        assertTrue(s.settled());
        assertEquals(100f, s.x(), 0.001f);
        assertEquals(200f, s.y(), 0.001f);
    }
}
