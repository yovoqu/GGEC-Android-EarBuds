package com.ggec.iot.ui.device.find;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * 验证查找设备页状态机模型 {@link FindDevicePhase} 与 {@link FindDeviceUiState} 的纯语义。
 */
public final class FindDeviceUiStateTest {

    @Test
    public void idleStateIsDisconnectedAndNotInteractive() {
        FindDeviceUiState state = FindDeviceUiState.idle();
        assertTrue(state.phase() instanceof FindDevicePhase.Disconnected);
        assertFalse(state.interactive());
        assertFalse(state.phase().isRinging());
        assertEquals("", state.name());
    }

    @Test
    public void idlePhaseIsInteractiveWithoutRinging() {
        FindDeviceUiState state = new FindDeviceUiState("HS02", new FindDevicePhase.Idle());
        assertTrue(state.interactive());
        assertFalse(state.phase().isRinging());
        assertFalse(state.phase().isRinging(FindDevicePhase.RingSide.LEFT));
        assertFalse(state.phase().isRinging(FindDevicePhase.RingSide.RIGHT));
    }

    @Test
    public void ringingPhaseDistinguishesLeftAndRightSides() {
        FindDeviceUiState left = new FindDeviceUiState(
                "HS02", new FindDevicePhase.Ringing(FindDevicePhase.RingSide.LEFT));
        assertTrue(left.interactive());
        assertTrue(left.phase().isRinging());
        assertTrue(left.phase().isRinging(FindDevicePhase.RingSide.LEFT));
        assertFalse(left.phase().isRinging(FindDevicePhase.RingSide.RIGHT));

        FindDeviceUiState right = new FindDeviceUiState(
                "HS02", new FindDevicePhase.Ringing(FindDevicePhase.RingSide.RIGHT));
        assertTrue(right.interactive());
        assertTrue(right.phase().isRinging());
        assertFalse(right.phase().isRinging(FindDevicePhase.RingSide.LEFT));
        assertTrue(right.phase().isRinging(FindDevicePhase.RingSide.RIGHT));
    }
}
