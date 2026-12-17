package com.ggec.iot.ui.device.home;

import android.content.Context;
import android.graphics.PorterDuff;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.StringRes;
import androidx.core.graphics.ColorUtils;

import com.ggec.iot.R;
import com.ggec.iot.domain.device.model.DeviceExtras;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.AppMotionSpecs;
import com.ggec.iot.ui.design.motion.LayoutBoundsChoreographer;
import com.ggec.iot.ui.design.motion.SurfaceEdgeAnimator;
import com.ggec.iot.ui.design.motion.SurfaceEdgeSpec;
import com.ggec.iot.ui.device.DeviceTheme;

/**
 * 定制组件：设备首页概览区（状态与形态胶囊 + 解耦的设备主图 + 自适应电量条）。
 *
 * <p>持久化持有卡片、状态胶囊、温度胶囊与电量条视图，状态变化时只做边缘色、可见性与
 * 电量数值的原地平滑过渡，不再整卡重建。</p>
 */
final class DeviceHeroSectionView {

    private final Context context;
    private final DeviceTheme theme;
    private final LinearLayout card;
    private final LinearLayout topRow;
    private final LinearLayout statusPill;
    private final View statusDot;
    private final TextView statusLabel;
    private final LinearLayout tempPill;
    private final View tempDot;
    private final TextView tempLabel;
    private final TextView typeChip;
    private final ImageView productArt;
    private final DeviceBatteryStrip batteryStrip;

    private int lastStatusTextRes;
    private int lastFormLabelRes;
    private int lastImageRes;
    private int lastDescRes;

    DeviceHeroSectionView(@NonNull Context context, @NonNull DeviceTheme theme) {
        this.context = context;
        this.theme = theme;

        card = new LinearLayout(context);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER_HORIZONTAL);
        card.setPadding(theme.dp(20f), theme.dp(16f), theme.dp(20f), theme.dp(20f));
        GradientDrawable heroBg = theme.roundedGradient(
                theme.heroTop, theme.card, DeviceTheme.HERO_RADIUS);
        heroBg.setStroke(Math.max(1, theme.dp(1f)), theme.cardStroke);
        card.setBackground(heroBg);
        card.setElevation(theme.dp(2f));

        // 顶部状态行
        topRow = new LinearLayout(context);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);

        statusPill = new LinearLayout(context);
        statusPill.setOrientation(LinearLayout.HORIZONTAL);
        statusPill.setGravity(Gravity.CENTER_VERTICAL);
        statusPill.setPadding(theme.dp(10f), theme.dp(5f), theme.dp(12f), theme.dp(5f));
        statusDot = new View(context);
        statusPill.addView(statusDot, new LinearLayout.LayoutParams(
                theme.dp(DeviceTheme.STATUS_DOT), theme.dp(DeviceTheme.STATUS_DOT)));
        statusLabel = theme.text(DeviceTheme.TEXT_SUBHEAD, theme.text2, DeviceTheme.Weight.MEDIUM);
        LinearLayout.LayoutParams statusLabelLp = wrapWrap();
        statusLabelLp.leftMargin = theme.dp(6f);
        statusPill.addView(statusLabel, statusLabelLp);
        SurfaceEdgeAnimator.apply(statusPill, statusPillSpec(false), false);
        SurfaceEdgeAnimator.apply(statusDot, dotSpec(theme.hint), false);
        topRow.addView(statusPill, wrapWrap());

        topRow.addView(new View(context), new LinearLayout.LayoutParams(0, 1, 1f));

        tempPill = new LinearLayout(context);
        tempPill.setOrientation(LinearLayout.HORIZONTAL);
        tempPill.setGravity(Gravity.CENTER_VERTICAL);
        tempPill.setPadding(theme.dp(9f), theme.dp(4f), theme.dp(10f), theme.dp(4f));
        tempPill.setVisibility(View.GONE);
        tempDot = new View(context);
        tempPill.addView(tempDot, new LinearLayout.LayoutParams(theme.dp(6f), theme.dp(6f)));
        tempLabel = theme.text(DeviceTheme.TEXT_CAPTION, theme.text2, DeviceTheme.Weight.MEDIUM);
        LinearLayout.LayoutParams tempLabelLp = wrapWrap();
        tempLabelLp.leftMargin = theme.dp(5f);
        tempPill.addView(tempLabel, tempLabelLp);
        SurfaceEdgeAnimator.apply(tempPill, tempPillSpec(false), false);
        SurfaceEdgeAnimator.apply(tempDot, dotSpec(theme.confirm), false);
        LinearLayout.LayoutParams tempParams = wrapWrap();
        tempParams.rightMargin = theme.dp(DeviceTheme.SPACE_S);
        topRow.addView(tempPill, tempParams);

        typeChip = theme.text(DeviceTheme.TEXT_CAPTION, theme.text3, DeviceTheme.Weight.MEDIUM);
        typeChip.setBackground(theme.rounded(
                ColorUtils.setAlphaComponent(theme.text1, 0x0A), 14f));
        typeChip.setPadding(theme.dp(10f), theme.dp(4f), theme.dp(10f), theme.dp(4f));
        topRow.addView(typeChip, wrapWrap());

        card.addView(topRow, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 中部产品主图 + 柔光
        FrameLayout area = new FrameLayout(context);
        View glow = new View(context);
        glow.setBackground(theme.radialGlow(
                ColorUtils.setAlphaComponent(theme.brand, 0x33), 180f));
        FrameLayout.LayoutParams glowParams = new FrameLayout.LayoutParams(
                theme.dp(180f), theme.dp(180f), Gravity.CENTER);
        area.addView(glow, glowParams);

        productArt = new ImageView(context);
        productArt.setColorFilter(theme.text3, PorterDuff.Mode.SRC_IN);
        productArt.setScaleType(ImageView.ScaleType.FIT_CENTER);
        FrameLayout.LayoutParams artParams = new FrameLayout.LayoutParams(
                theme.dp(140f), theme.dp(116f), Gravity.CENTER);
        area.addView(productArt, artParams);

        LinearLayout.LayoutParams productParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, theme.dp(148f));
        productParams.topMargin = theme.dp(8f);
        card.addView(area, productParams);

        // 底部电量条
        batteryStrip = new DeviceBatteryStrip(context, theme);
        LinearLayout.LayoutParams batteryParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        batteryParams.topMargin = theme.dp(DeviceTheme.SPACE_S);
        card.addView(batteryStrip.view(), batteryParams);
    }

    @NonNull
    View view() {
        return card;
    }

    void bind(@NonNull DeviceHomeUiState state) {
        boolean animate = card.isAttachedToWindow() && card.isLaidOut();
        boolean tempVisible = state.temperatureStatus() >= 0;
        boolean tempVisChanged = (tempPill.getVisibility() == View.VISIBLE) != tempVisible;
        if (animate && (tempVisChanged || lastFormLabelRes != state.heroVisual().formLabelRes()
                || lastStatusTextRes != state.statusTextRes())) {
            LayoutBoundsChoreographer.beginBoundsTransition(topRow, AppTokens.DURATION_EDGE);
        }

        // 状态胶囊
        SurfaceEdgeAnimator.apply(statusPill, statusPillSpec(state.statusOnline()), animate);
        SurfaceEdgeAnimator.apply(statusDot,
                dotSpec(state.statusOnline() ? theme.confirm : theme.hint), animate);
        if (lastStatusTextRes != state.statusTextRes()) {
            lastStatusTextRes = state.statusTextRes();
            statusLabel.setText(state.statusTextRes());
        }

        // 温度胶囊
        AppMotion.setVisibilityScaleFade(tempPill, tempVisible, animate);
        if (tempVisible) {
            boolean overheat = state.temperatureStatus() == DeviceExtras.TEMP_OVERHEAT;
            SurfaceEdgeAnimator.apply(tempPill, tempPillSpec(overheat), animate);
            SurfaceEdgeAnimator.apply(tempDot,
                    dotSpec(overheat ? theme.alert : theme.confirm), animate);
            tempLabel.setText(overheat ? R.string.device_temp_overheat : R.string.device_temp_normal);
            AppMotion.animateTextColor(tempLabel, overheat ? theme.alert : theme.text2,
                    animate ? AppTokens.DURATION_EDGE : 0L);
        }

        // 设备形态标签与主图
        DeviceHomeUiState.HeroVisual visual = state.heroVisual();
        if (lastFormLabelRes != visual.formLabelRes()) {
            lastFormLabelRes = visual.formLabelRes();
            typeChip.setText(visual.formLabelRes());
        }
        if (lastImageRes != visual.imageRes()) {
            boolean swapAnimate = lastImageRes != 0 && animate;
            lastImageRes = visual.imageRes();
            if (swapAnimate) {
                productArt.animate().cancel();
                productArt.setAlpha(0f);
                productArt.setImageResource(visual.imageRes());
                productArt.animate()
                        .alpha(1f)
                        .setDuration(AppTokens.DURATION_NORMAL)
                        .setInterpolator(AppMotionSpecs.Curves.EMPHASIZED_DECELERATE)
                        .start();
            } else {
                productArt.setImageResource(visual.imageRes());
            }
        }
        if (lastDescRes != visual.descRes()) {
            lastDescRes = visual.descRes();
            productArt.setContentDescription(context.getString(visual.descRes()));
        }

        batteryStrip.bind(state.batterySlots());
    }

    @NonNull
    private SurfaceEdgeSpec statusPillSpec(boolean online) {
        int bg = online
                ? ColorUtils.setAlphaComponent(theme.confirm, theme.dark ? 0x22 : 0x14)
                : ColorUtils.setAlphaComponent(theme.text1, 0x0D);
        return SurfaceEdgeSpec.rounded(bg, 0, 0f, theme.base.dpf(20f), 0f);
    }

    @NonNull
    private SurfaceEdgeSpec tempPillSpec(boolean overheat) {
        int accent = overheat ? theme.alert : theme.confirm;
        int bg = ColorUtils.setAlphaComponent(accent, overheat ? 0x1A : 0x14);
        return SurfaceEdgeSpec.rounded(bg, 0, 0f, theme.base.dpf(14f), 0f);
    }

    @NonNull
    private SurfaceEdgeSpec dotSpec(int color) {
        return SurfaceEdgeSpec.oval(color, 0, 0f, 0f);
    }

    private static LinearLayout.LayoutParams wrapWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }
}
