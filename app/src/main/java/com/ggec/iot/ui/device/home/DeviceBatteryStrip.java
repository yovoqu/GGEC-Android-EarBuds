package com.ggec.iot.ui.device.home;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import androidx.core.graphics.ColorUtils;

import com.ggec.iot.R;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.LayoutBoundsChoreographer;
import com.ggec.iot.ui.device.DeviceFormats;
import com.ggec.iot.ui.device.DeviceTheme;
import com.ggec.iot.ui.device.component.BatteryGlyphView;

import java.util.ArrayList;
import java.util.List;

/**
 * 定制组件：概览区电量条。根据传入的 {@link DeviceHomeUiState.BatterySlot} 列表自适应单槽（如整机电量）
 * 或多槽（如左耳 / 右耳 / 充电盒），槽位数量不变时原地平滑更新电量条与充电状态，避免重建闪烁。
 */
final class DeviceBatteryStrip {

    private final Context context;
    private final DeviceTheme theme;
    private final LinearLayout strip;
    private final List<SlotHolder> holders = new ArrayList<>();
    private int lastSlotCount = -1;

    DeviceBatteryStrip(@NonNull Context context, @NonNull DeviceTheme theme) {
        this.context = context;
        this.theme = theme;
        this.strip = new LinearLayout(context);
        this.strip.setOrientation(LinearLayout.HORIZONTAL);
        this.strip.setGravity(Gravity.CENTER);
    }

    @NonNull
    View view() {
        return strip;
    }

    void bind(@NonNull List<DeviceHomeUiState.BatterySlot> slots) {
        boolean animate = strip.isAttachedToWindow() && strip.isLaidOut();
        if (slots.size() == lastSlotCount && holders.size() == slots.size()) {
            for (int i = 0; i < slots.size(); i++) {
                holders.get(i).bind(slots.get(i), animate);
            }
            return;
        }
        if (lastSlotCount >= 0 && animate) {
            LayoutBoundsChoreographer.beginBoundsTransition(strip, AppTokens.DURATION_HEIGHT);
        }
        lastSlotCount = slots.size();
        strip.removeAllViews();
        holders.clear();
        if (slots.size() == 1) {
            SlotHolder holder = createHolder(true);
            holder.bind(slots.get(0), false);
            holders.add(holder);
            strip.addView(holder.cell, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            return;
        }
        for (DeviceHomeUiState.BatterySlot slot : slots) {
            SlotHolder holder = createHolder(false);
            holder.bind(slot, false);
            holders.add(holder);
            strip.addView(holder.cell, weight());
        }
    }

    @NonNull
    private SlotHolder createHolder(boolean single) {
        LinearLayout cell = new LinearLayout(context);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        if (single) {
            cell.setBackground(theme.rounded(
                    ColorUtils.setAlphaComponent(theme.text1, 0x08), 14f));
            cell.setPadding(theme.dp(24f), theme.dp(10f), theme.dp(24f), theme.dp(10f));
        }

        TextView label = theme.text(DeviceTheme.TEXT_CAPTION, theme.text3);
        label.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.addView(label, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowParams.topMargin = theme.dp(DeviceTheme.SPACE_XS);
        cell.addView(row, rowParams);

        BatteryGlyphView glyph = new BatteryGlyphView(context);
        row.addView(glyph, new LinearLayout.LayoutParams(
                theme.dp(DeviceTheme.BATTERY_GLYPH_WIDTH),
                theme.dp(DeviceTheme.BATTERY_GLYPH_HEIGHT)));

        TextView value = theme.text(18f, theme.text1, DeviceTheme.Weight.MEDIUM);
        LinearLayout.LayoutParams valueParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        valueParams.leftMargin = theme.dp(7f);
        row.addView(value, valueParams);

        ImageView bolt = theme.icon(R.drawable.ic_ai_bolt, theme.brand);
        bolt.setVisibility(View.GONE);
        LinearLayout.LayoutParams boltParams = new LinearLayout.LayoutParams(
                theme.dp(14f), theme.dp(14f));
        boltParams.leftMargin = theme.dp(3f);
        row.addView(bolt, boltParams);

        return new SlotHolder(cell, label, glyph, value, bolt);
    }

    @ColorInt
    private static int tintFor(@NonNull DeviceTheme theme, int level) {
        if (level < 0) {
            return theme.hint;
        }
        if (level <= 20) {
            return theme.alert;
        }
        return theme.confirm;
    }

    private static LinearLayout.LayoutParams weight() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    }

    private final class SlotHolder {
        private final LinearLayout cell;
        private final TextView label;
        private final BatteryGlyphView glyph;
        private final TextView value;
        private final ImageView bolt;
        @StringRes
        private int lastLabelRes;

        private SlotHolder(@NonNull LinearLayout cell,
                           @NonNull TextView label,
                           @NonNull BatteryGlyphView glyph,
                           @NonNull TextView value,
                           @NonNull ImageView bolt) {
            this.cell = cell;
            this.label = label;
            this.glyph = glyph;
            this.value = value;
            this.bolt = bolt;
        }

        private void bind(@NonNull DeviceHomeUiState.BatterySlot slot, boolean animate) {
            if (slot.labelRes() != lastLabelRes) {
                lastLabelRes = slot.labelRes();
                label.setText(slot.labelRes());
            }
            int level = slot.level();
            glyph.setState(level, slot.charging(), tintFor(theme, level));
            String nextText = DeviceFormats.battery(level);
            if (!nextText.contentEquals(value.getText())) {
                value.setText(nextText);
            }
            AppMotion.animateTextColor(value, level < 0 ? theme.text3 : theme.text1,
                    animate ? AppTokens.DURATION_EDGE : 0L);
            AppMotion.setVisibilityScaleFade(bolt, slot.charging(), animate);
        }
    }
}
