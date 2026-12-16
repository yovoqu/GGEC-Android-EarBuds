package com.ggec.iot.ui.device.settings.section;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.ggec.iot.domain.device.model.CapabilityOption;
import com.ggec.iot.domain.device.model.DeviceCapabilityGroup;
import com.ggec.iot.ui.device.DeviceCapabilityIds;
import com.ggec.iot.ui.device.settings.DeviceSettingRow;
import com.ggec.iot.ui.device.settings.DeviceSettingsUiState;

import org.junit.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 「手势控制」纯拆解模型单测：验证 HS02/HS01 扁平选项拆解为鸿蒙风格 Tab 与左/右耳槽位。 */
public final class ControlGestureModelTest {

    @Test
    public void buildTabs_splitsHs02TapAndPressIntoDistinctTabsWithEarSlots() {
        DeviceSettingRow.Choice tap = new DeviceSettingRow.Choice(
                DeviceCapabilityIds.TOUCH_TAP,
                "轻触触控",
                Optional.empty(),
                List.of(
                        new CapabilityOption("1:1:0", "左耳 · 双击 · 播放/暂停"),
                        new CapabilityOption("1:1:1", "左耳 · 双击 · 音量加"),
                        new CapabilityOption("2:1:0", "右耳 · 双击 · 播放/暂停"),
                        new CapabilityOption("1:2:0", "左耳 · 三击 · 录音"),
                        new CapabilityOption("2:2:1", "右耳 · 三击 · 语音助手")),
                Optional.of("1:1:1,2:1:0,1:2:0,2:2:1"));
        DeviceSettingRow.Choice pressLong = new DeviceSettingRow.Choice(
                DeviceCapabilityIds.TOUCH_LONG,
                "长按触控",
                Optional.empty(),
                List.of(
                        new CapabilityOption("0:3", "左右耳 · 游戏模式"),
                        new CapabilityOption("1:3", "左耳 · 游戏模式"),
                        new CapabilityOption("2:3", "右耳 · 游戏模式")),
                Optional.of("1:3,2:3"));
        DeviceSettingRow.Action reset = new DeviceSettingRow.Action(
                DeviceCapabilityIds.RESET_CONTROL,
                "重置触控设置",
                DeviceSettingRow.ActionKind.RESET_CONTROL);

        DeviceSettingsUiState state = new DeviceSettingsUiState(
                DeviceCapabilityGroup.CONTROL, 0, true, true,
                List.of(tap, pressLong, reset), Map.of(), Optional.empty(), List.of());

        List<ControlGestureModel.GestureTab> tabs = ControlGestureModel.buildTabs(state);
        assertEquals(3, tabs.size());
        assertEquals(ControlGestureModel.TabKind.TAP_DOUBLE, tabs.get(0).kind());
        assertEquals(2, tabs.get(0).slots().size());
        assertEquals(2, tabs.get(0).slots().get(0).actions().size());
        assertEquals("播放/暂停", tabs.get(0).slots().get(0).actions().get(0).label());
        assertEquals(Optional.of("音量加"), tabs.get(0).slots().get(0).selectedLabel());
        assertEquals(Optional.of("播放/暂停"), tabs.get(0).slots().get(1).selectedLabel());

        assertEquals(ControlGestureModel.TabKind.TAP_TRIPLE, tabs.get(1).kind());
        assertEquals(2, tabs.get(1).slots().size());
        assertEquals(Optional.of("录音"), tabs.get(1).slots().get(0).selectedLabel());
        assertEquals(Optional.of("语音助手"), tabs.get(1).slots().get(1).selectedLabel());

        assertEquals(ControlGestureModel.TabKind.PRESS_LONG, tabs.get(2).kind());
        assertEquals(3, tabs.get(2).slots().size());
        assertEquals(Optional.of("游戏模式"), tabs.get(2).slots().get(0).selectedLabel());
        assertEquals(Optional.of("游戏模式"), tabs.get(2).slots().get(1).selectedLabel());
        assertEquals(Optional.of("游戏模式"), tabs.get(2).slots().get(2).selectedLabel());

        assertTrue(ControlGestureModel.hasResetAction(state));
    }

    @Test
    public void buildTabs_supportsHs01UnifiedTapWithoutEarSide() {
        DeviceSettingRow.Choice tapV11 = new DeviceSettingRow.Choice(
                DeviceCapabilityIds.TOUCH_TAP,
                "轻触触控",
                Optional.empty(),
                List.of(
                        new CapabilityOption("0:0", "双击 · 播放/暂停"),
                        new CapabilityOption("1:5", "三击 · 语音助手")));
        DeviceSettingsUiState state = new DeviceSettingsUiState(
                DeviceCapabilityGroup.CONTROL, 0, true, true,
                List.of(tapV11), Map.of(), Optional.empty(), List.of());

        List<ControlGestureModel.GestureTab> tabs = ControlGestureModel.buildTabs(state);
        assertEquals(2, tabs.size());
        assertEquals(1, tabs.get(0).slots().size());
        assertEquals("播放/暂停", tabs.get(0).slots().get(0).actions().get(0).label());
        assertEquals(1, tabs.get(1).slots().size());
        assertEquals("语音助手", tabs.get(1).slots().get(0).actions().get(0).label());
        assertFalse(ControlGestureModel.hasResetAction(state));
    }
}
