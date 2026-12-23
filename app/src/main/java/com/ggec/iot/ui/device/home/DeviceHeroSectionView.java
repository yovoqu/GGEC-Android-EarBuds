package com.ggec.iot.ui.device.home;

import android.content.Context;
import android.graphics.PorterDuff;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;

import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.AppMotionSpecs;
import com.ggec.iot.ui.design.motion.RadarPulseView;
import com.ggec.iot.ui.device.DeviceTheme;

/**
 * 无边框沉浸式硬件展台：直接融入 Radix Sand 暖陶画布（彻底抛弃旧版“白框套白圈”的笨重容器），
 * 上方呈现精密工业风硬件主图 + 连接中信号橙细线雷达波纹，下方紧接一体式瓷白遥测电量条。
 */
final class DeviceHeroSectionView {

    private final Context context;
    private final DeviceTheme theme;
    private final LinearLayout root;
    private final RadarPulseView radarPulse;
    private final ImageView productArt;
    private final DeviceBatteryStrip batteryStrip;

    private int lastImageRes;
    private int lastDescRes;

    DeviceHeroSectionView(@NonNull Context context, @NonNull DeviceTheme theme) {
        this.context = context;
        this.theme = theme;

        root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setClipChildren(false);
        root.setClipToPadding(false);

        // 1. 无边框硬件主图舞台 + 信号橙细线雷达波纹
        FrameLayout stage = new FrameLayout(context);
        stage.setClipChildren(false);
        stage.setClipToPadding(false);

        radarPulse = new RadarPulseView(context);
        radarPulse.setColor(theme.brand);
        radarPulse.setActive(false);
        stage.addView(radarPulse, new FrameLayout.LayoutParams(
                theme.dp(156f), theme.dp(156f), Gravity.CENTER));

        productArt = new ImageView(context);
        productArt.setColorFilter(theme.text1, PorterDuff.Mode.SRC_IN);
        productArt.setScaleType(ImageView.ScaleType.FIT_CENTER);
        stage.addView(productArt, new FrameLayout.LayoutParams(
                theme.dp(136f), theme.dp(112f), Gravity.CENTER));

        root.addView(stage, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, theme.dp(140f)));

        // 2. 紧贴展台的一体式瓷白电量遥测条
        batteryStrip = new DeviceBatteryStrip(context, theme);
        LinearLayout.LayoutParams batteryLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        batteryLp.topMargin = theme.dp(8f);
        root.addView(batteryStrip.view(), batteryLp);
    }

    @NonNull
    View view() {
        return root;
    }

    void bind(@NonNull DeviceHomeUiState state) {
        boolean animate = root.isAttachedToWindow() && root.isLaidOut();
        DeviceHomePhase phase = state.phase();
        boolean online = phase.isOnline();
        boolean connecting = phase.isConnecting();

        radarPulse.setActive(connecting);

        DeviceHomeUiState.HeroVisual visual = state.heroVisual();
        productArt.setColorFilter(online || connecting ? theme.text1 : theme.text3,
                PorterDuff.Mode.SRC_IN);
        float targetArtAlpha = (online || connecting) ? 0.96f : 0.42f;
        if (lastImageRes != visual.imageRes()) {
            boolean swapAnimate = lastImageRes != 0 && animate;
            lastImageRes = visual.imageRes();
            if (swapAnimate) {
                productArt.animate().cancel();
                productArt.setAlpha(0f);
                productArt.setImageResource(visual.imageRes());
                productArt.animate()
                        .alpha(targetArtAlpha)
                        .setDuration(AppTokens.DURATION_NORMAL)
                        .setInterpolator(AppMotionSpecs.Curves.EMPHASIZED_DECELERATE)
                        .start();
            } else {
                productArt.setImageResource(visual.imageRes());
                productArt.setAlpha(targetArtAlpha);
            }
        } else {
            AppMotion.animateAlpha(productArt, targetArtAlpha, animate ? AppTokens.DURATION_NORMAL : 0L);
        }
        if (lastDescRes != visual.descRes()) {
            lastDescRes = visual.descRes();
            productArt.setContentDescription(context.getString(visual.descRes()));
        }

        batteryStrip.bind(state.batterySlots());
    }
}
