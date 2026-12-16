package com.ggec.iot.ui.device.home;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.graphics.ColorUtils;

import com.ggec.iot.R;
import com.ggec.iot.domain.device.model.DeviceExtras;
import com.ggec.iot.ui.device.DeviceTheme;

/**
 * 定制组件：设备首页概览区（状态与形态胶囊 + 解耦的设备主图 + 自适应电量条）。
 */
final class DeviceHeroSectionView {

    private DeviceHeroSectionView() {
    }

    @NonNull
    static View create(@NonNull Context context, @NonNull DeviceTheme theme,
                       @NonNull DeviceHomeUiState state) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(theme.dp(20f), theme.dp(16f), theme.dp(20f), theme.dp(20f));
        android.graphics.drawable.GradientDrawable heroBg = theme.roundedGradient(
                theme.heroTop, theme.card, DeviceTheme.HERO_RADIUS);
        heroBg.setStroke(Math.max(1, theme.dp(1f)), theme.cardStroke);
        card.setBackground(heroBg);
        card.setElevation(theme.dp(2f));

        card.addView(topRow(context, theme, state), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(product(context, theme, state.heroVisual()), productParams(theme));
        View battery = DeviceBatteryStrip.create(context, theme, state.batterySlots());
        LinearLayout.LayoutParams batteryParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        batteryParams.topMargin = theme.dp(DeviceTheme.SPACE_S);
        card.addView(battery, batteryParams);
        return card;
    }

    private static View topRow(@NonNull Context context, @NonNull DeviceTheme theme,
                               @NonNull DeviceHomeUiState state) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.addView(statusPill(context, theme, state), wrapWrap());

        View spacer = new View(context);
        row.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        if (state.temperatureStatus() >= 0) {
            LinearLayout.LayoutParams tempParams = wrapWrap();
            tempParams.rightMargin = theme.dp(DeviceTheme.SPACE_S);
            row.addView(temperaturePill(context, theme, state.temperatureStatus()), tempParams);
        }

        TextView typeChip = theme.text(DeviceTheme.TEXT_CAPTION, theme.text3,
                DeviceTheme.Weight.MEDIUM);
        typeChip.setText(state.heroVisual().formLabelRes());
        typeChip.setBackground(theme.rounded(
                ColorUtils.setAlphaComponent(theme.text1, 0x0A), 14f));
        typeChip.setPadding(theme.dp(10f), theme.dp(4f), theme.dp(10f), theme.dp(4f));
        row.addView(typeChip, wrapWrap());
        return row;
    }

    private static View temperaturePill(@NonNull Context context, @NonNull DeviceTheme theme,
                                        int temperatureStatus) {
        boolean overheat = temperatureStatus == DeviceExtras.TEMP_OVERHEAT;
        int accent = overheat ? theme.alert : theme.confirm;
        int bg = ColorUtils.setAlphaComponent(accent, overheat ? 0x1A : 0x14);

        LinearLayout pill = new LinearLayout(context);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setBackground(theme.rounded(bg, 14f));
        pill.setPadding(theme.dp(9f), theme.dp(4f), theme.dp(10f), theme.dp(4f));

        View dot = new View(context);
        dot.setBackground(theme.circle(accent));
        pill.addView(dot, new LinearLayout.LayoutParams(
                theme.dp(6f), theme.dp(6f)));

        TextView label = theme.text(DeviceTheme.TEXT_CAPTION,
                overheat ? theme.alert : theme.text2, DeviceTheme.Weight.MEDIUM);
        label.setText(overheat ? R.string.device_temp_overheat : R.string.device_temp_normal);
        LinearLayout.LayoutParams labelParams = wrapWrap();
        labelParams.leftMargin = theme.dp(5f);
        pill.addView(label, labelParams);
        return pill;
    }

    private static View statusPill(@NonNull Context context, @NonNull DeviceTheme theme,
                                   @NonNull DeviceHomeUiState state) {
        LinearLayout pill = new LinearLayout(context);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setBackground(theme.rounded(ColorUtils.setAlphaComponent(theme.text1, 0x0D), 20f));
        pill.setPadding(theme.dp(10f), theme.dp(5f), theme.dp(12f), theme.dp(5f));

        View dot = new View(context);
        dot.setBackground(theme.circle(state.statusOnline() ? theme.confirm : theme.hint));
        pill.addView(dot, new LinearLayout.LayoutParams(
                theme.dp(DeviceTheme.STATUS_DOT), theme.dp(DeviceTheme.STATUS_DOT)));

        TextView label = theme.text(DeviceTheme.TEXT_SUBHEAD, theme.text2, DeviceTheme.Weight.MEDIUM);
        label.setText(state.statusTextRes());
        LinearLayout.LayoutParams labelParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        labelParams.leftMargin = theme.dp(6f);
        pill.addView(label, labelParams);
        return pill;
    }

    private static View product(@NonNull Context context, @NonNull DeviceTheme theme,
                                @NonNull DeviceHomeUiState.HeroVisual visual) {
        FrameLayout area = new FrameLayout(context);
        View glow = new View(context);
        glow.setBackground(theme.radialGlow(
                ColorUtils.setAlphaComponent(theme.brand, 0x33), 180f));
        FrameLayout.LayoutParams glowParams = new FrameLayout.LayoutParams(
                theme.dp(180f), theme.dp(180f));
        glowParams.gravity = Gravity.CENTER;
        area.addView(glow, glowParams);

        ImageView art = theme.icon(visual.imageRes(), theme.text3);
        art.setContentDescription(context.getString(visual.descRes()));
        FrameLayout.LayoutParams artParams = new FrameLayout.LayoutParams(
                theme.dp(140f), theme.dp(116f));
        artParams.gravity = Gravity.CENTER;
        area.addView(art, artParams);
        return area;
    }

    private static LinearLayout.LayoutParams productParams(@NonNull DeviceTheme theme) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, theme.dp(148f));
        params.topMargin = theme.dp(8f);
        return params;
    }

    private static LinearLayout.LayoutParams wrapWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }
}
