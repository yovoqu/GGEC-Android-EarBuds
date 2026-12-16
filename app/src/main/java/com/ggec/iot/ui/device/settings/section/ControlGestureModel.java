package com.ggec.iot.ui.device.settings.section;

import androidx.annotation.NonNull;
import androidx.annotation.StringRes;

import com.ggec.iot.R;
import com.ggec.iot.domain.device.model.CapabilityOption;
import com.ggec.iot.ui.device.DeviceCapabilityIds;
import com.ggec.iot.ui.device.settings.DeviceSettingRow;
import com.ggec.iot.ui.device.settings.DeviceSettingsUiState;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 「手势控制」纯数据拆解模型：把 Biz 上报的扁平触控/按压 {@link DeviceSettingRow.Choice}
 * 拆解为大厂鸿蒙风格的手势 Tab（敲击两下 / 敲击三下 / 长按 / 短按 / 双按）与各耳侧槽位。
 *
 * <p>纯函数、零 Android View 依赖、零机型硬编码，完全由能力描述符驱动。</p>
 */
public final class ControlGestureModel {

    public enum TabKind {
        TAP_DOUBLE,
        TAP_TRIPLE,
        PRESS_LONG,
        PRESS_SHORT,
        PRESS_DOUBLE
    }

    public record ActionItem(@NonNull String optionId, @NonNull String label) {
    }

    public record GestureSlot(@NonNull String slotKey,
                              @NonNull String capabilityId,
                              @StringRes int labelRes,
                              @NonNull List<ActionItem> actions) {
    }

    public record GestureTab(@NonNull TabKind kind,
                             @StringRes int titleRes,
                             @StringRes int hintRes,
                             @NonNull List<GestureSlot> slots) {
    }

    private ControlGestureModel() {
    }

    @NonNull
    public static List<GestureTab> buildTabs(@NonNull DeviceSettingsUiState state) {
        Map<String, DeviceSettingRow.Choice> choices = new LinkedHashMap<>();
        for (DeviceSettingRow row : state.rows()) {
            if (row instanceof DeviceSettingRow.Choice choice) {
                choices.put(choice.capabilityId(), choice);
            }
        }
        List<GestureTab> tabs = new ArrayList<>();
        DeviceSettingRow.Choice tap = choices.get(DeviceCapabilityIds.TOUCH_TAP);
        if (tap != null) {
            addTapTabs(tap, tabs);
        }
        DeviceSettingRow.Choice pressLong = choices.get(DeviceCapabilityIds.TOUCH_LONG);
        if (pressLong != null) {
            addPressTab(pressLong, TabKind.PRESS_LONG,
                    R.string.gesture_tab_press_long, R.string.gesture_hint_press_long, tabs);
        }
        DeviceSettingRow.Choice pressShort = choices.get(DeviceCapabilityIds.TOUCH_SHORT);
        if (pressShort != null) {
            addPressTab(pressShort, TabKind.PRESS_SHORT,
                    R.string.gesture_tab_press_short, R.string.gesture_hint_press_short, tabs);
        }
        DeviceSettingRow.Choice pressDouble = choices.get(DeviceCapabilityIds.TOUCH_DOUBLE);
        if (pressDouble != null) {
            addPressTab(pressDouble, TabKind.PRESS_DOUBLE,
                    R.string.gesture_tab_press_double, R.string.gesture_hint_press_double, tabs);
        }
        return List.copyOf(tabs);
    }

    public static boolean hasResetAction(@NonNull DeviceSettingsUiState state) {
        for (DeviceSettingRow row : state.rows()) {
            if (row instanceof DeviceSettingRow.Action action
                    && DeviceCapabilityIds.RESET_CONTROL.equals(action.capabilityId())) {
                return true;
            }
        }
        return false;
    }

    private static void addTapTabs(@NonNull DeviceSettingRow.Choice row,
                                   @NonNull List<GestureTab> out) {
        List<ActionItem> leftDouble = new ArrayList<>();
        List<ActionItem> rightDouble = new ArrayList<>();
        List<ActionItem> leftTriple = new ArrayList<>();
        List<ActionItem> rightTriple = new ArrayList<>();
        List<ActionItem> unifiedDouble = new ArrayList<>();
        List<ActionItem> unifiedTriple = new ArrayList<>();

        for (CapabilityOption option : row.options()) {
            String[] parts = option.id().split(":");
            String actionLabel = leafTitle(option.title());
            ActionItem item = new ActionItem(option.id(), actionLabel);
            if (parts.length == 3) {
                // HS02: <earSide 1=L,2=R>:<tapType 1=2x,2=3x>:<func>
                String earSide = parts[0];
                String tapType = parts[1];
                if ("1".equals(tapType)) {
                    if ("1".equals(earSide)) {
                        leftDouble.add(item);
                    } else if ("2".equals(earSide)) {
                        rightDouble.add(item);
                    }
                } else if ("2".equals(tapType)) {
                    if ("1".equals(earSide)) {
                        leftTriple.add(item);
                    } else if ("2".equals(earSide)) {
                        rightTriple.add(item);
                    }
                }
            } else if (parts.length == 2) {
                // HS01 V11: <tapType 0=2x,1=3x>:<func>
                if ("0".equals(parts[0])) {
                    unifiedDouble.add(item);
                } else if ("1".equals(parts[0])) {
                    unifiedTriple.add(item);
                }
            }
        }

        List<GestureSlot> doubleSlots = new ArrayList<>();
        if (!leftDouble.isEmpty()) {
            doubleSlots.add(new GestureSlot("tap_double_left", row.capabilityId(),
                    R.string.gesture_slot_left, List.copyOf(leftDouble)));
        }
        if (!rightDouble.isEmpty()) {
            doubleSlots.add(new GestureSlot("tap_double_right", row.capabilityId(),
                    R.string.gesture_slot_right, List.copyOf(rightDouble)));
        }
        if (doubleSlots.isEmpty() && !unifiedDouble.isEmpty()) {
            doubleSlots.add(new GestureSlot("tap_double_unified", row.capabilityId(),
                    R.string.gesture_slot_unified, List.copyOf(unifiedDouble)));
        }
        if (!doubleSlots.isEmpty()) {
            out.add(new GestureTab(TabKind.TAP_DOUBLE, R.string.gesture_tab_tap_double,
                    R.string.gesture_hint_tap, List.copyOf(doubleSlots)));
        }

        List<GestureSlot> tripleSlots = new ArrayList<>();
        if (!leftTriple.isEmpty()) {
            tripleSlots.add(new GestureSlot("tap_triple_left", row.capabilityId(),
                    R.string.gesture_slot_left, List.copyOf(leftTriple)));
        }
        if (!rightTriple.isEmpty()) {
            tripleSlots.add(new GestureSlot("tap_triple_right", row.capabilityId(),
                    R.string.gesture_slot_right, List.copyOf(rightTriple)));
        }
        if (tripleSlots.isEmpty() && !unifiedTriple.isEmpty()) {
            tripleSlots.add(new GestureSlot("tap_triple_unified", row.capabilityId(),
                    R.string.gesture_slot_unified, List.copyOf(unifiedTriple)));
        }
        if (!tripleSlots.isEmpty()) {
            out.add(new GestureTab(TabKind.TAP_TRIPLE, R.string.gesture_tab_tap_triple,
                    R.string.gesture_hint_tap, List.copyOf(tripleSlots)));
        }
    }

    private static void addPressTab(@NonNull DeviceSettingRow.Choice row,
                                    @NonNull TabKind kind,
                                    @StringRes int titleRes,
                                    @StringRes int hintRes,
                                    @NonNull List<GestureTab> out) {
        List<ActionItem> left = new ArrayList<>();
        List<ActionItem> right = new ArrayList<>();
        List<ActionItem> both = new ArrayList<>();

        for (CapabilityOption option : row.options()) {
            String[] parts = option.id().split(":");
            if (parts.length != 2) {
                continue;
            }
            ActionItem item = new ActionItem(option.id(), leafTitle(option.title()));
            if ("1".equals(parts[0])) {
                left.add(item);
            } else if ("2".equals(parts[0])) {
                right.add(item);
            } else if ("0".equals(parts[0])) {
                both.add(item);
            }
        }

        List<GestureSlot> slots = new ArrayList<>();
        String prefix = kind.name().toLowerCase();
        if (!left.isEmpty()) {
            slots.add(new GestureSlot(prefix + "_left", row.capabilityId(),
                    R.string.gesture_slot_left, List.copyOf(left)));
        }
        if (!right.isEmpty()) {
            slots.add(new GestureSlot(prefix + "_right", row.capabilityId(),
                    R.string.gesture_slot_right, List.copyOf(right)));
        }
        if (!both.isEmpty()) {
            slots.add(new GestureSlot(prefix + "_both", row.capabilityId(),
                    R.string.gesture_slot_both, List.copyOf(both)));
        }
        if (!slots.isEmpty()) {
            out.add(new GestureTab(kind, titleRes, hintRes, List.copyOf(slots)));
        }
    }

    @NonNull
    static String leafTitle(@NonNull String rawTitle) {
        int sep = rawTitle.lastIndexOf('·');
        if (sep >= 0 && sep + 1 < rawTitle.length()) {
            return rawTitle.substring(sep + 1).trim();
        }
        return rawTitle.trim();
    }
}
