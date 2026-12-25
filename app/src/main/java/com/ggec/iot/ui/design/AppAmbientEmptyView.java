package com.ggec.iot.ui.design;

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

import androidx.annotation.ColorInt;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.core.graphics.ColorUtils;

import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.HeightRevealAnimator;
import com.ggec.iot.ui.design.motion.RadarPulseView;

import java.util.List;

/**
 * 极简高级光感风空状态容器：柔和径向极光光晕 + 可选雷达扩散波纹 + 悬浮徽标圆盘 + 编辑级居中排版 + 可选主行动胶囊与脚注。
 */
public final class AppAmbientEmptyView extends LinearLayout {

    private final AppTheme theme;
    private final FrameLayout emblemHost;
    private final View auraGlow;
    private final RadarPulseView radarPulse;
    private final FrameLayout badgeCircle;
    private final ImageView emblemIcon;
    private final TextView titleView;
    private final TextView actionButton;
    private final TextView footnoteView;

    private boolean animated;

    public AppAmbientEmptyView(@NonNull Context context, @NonNull AppTheme theme) {
        super(context);
        this.theme = theme;
        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER_HORIZONTAL);
        setClipChildren(false);
        setClipToPadding(false);

        int auraSize = theme.dp(152f);
        emblemHost = new FrameLayout(context);
        emblemHost.setClipChildren(false);
        emblemHost.setClipToPadding(false);

        auraGlow = new View(context);
        auraGlow.setBackground(theme.radialGlow(
                ColorUtils.setAlphaComponent(theme.aiGlowMid, theme.dark ? 0x38 : 0x1E), 152f));
        emblemHost.addView(auraGlow, new FrameLayout.LayoutParams(
                auraSize, auraSize, Gravity.CENTER));

        radarPulse = new RadarPulseView(context);
        radarPulse.setColor(theme.brand);
        radarPulse.setActive(false);
        emblemHost.addView(radarPulse, new FrameLayout.LayoutParams(
                auraSize, auraSize, Gravity.CENTER));

        int badgeSize = theme.dp(72f);
        badgeCircle = new FrameLayout(context);
        GradientDrawable badgeBg = theme.circleStroke(
                theme.surfaceElevated, theme.strokeGlass, 1f);
        badgeCircle.setBackground(badgeBg);
        badgeCircle.setElevation(theme.dp(6f));
        badgeCircle.setOutlineSpotShadowColor(ColorUtils.setAlphaComponent(
                theme.dark ? AppTheme.MEDIA_BLACK : theme.aiGlowMid, theme.dark ? 0x50 : 0x1A));
        badgeCircle.setOutlineAmbientShadowColor(ColorUtils.setAlphaComponent(
                theme.dark ? AppTheme.MEDIA_BLACK : theme.text1, theme.dark ? 0x28 : 0x0A));

        emblemIcon = new ImageView(context);
        emblemIcon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int iconSize = theme.dp(32f);
        badgeCircle.addView(emblemIcon, new FrameLayout.LayoutParams(
                iconSize, iconSize, Gravity.CENTER));
        emblemHost.addView(badgeCircle, new FrameLayout.LayoutParams(
                badgeSize, badgeSize, Gravity.CENTER));

        LayoutParams emblemLp = new LayoutParams(auraSize, auraSize);
        addView(emblemHost, emblemLp);

        titleView = theme.text(AppTokens.TEXT_HEADLINE, theme.text1, AppTheme.Weight.MEDIUM);
        titleView.setGravity(Gravity.CENTER);
        titleView.setLineSpacing(theme.dpf(4f), 1f);
        titleView.setLetterSpacing(-0.015f);
        LayoutParams titleLp = new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleLp.topMargin = theme.dp(AppTokens.SPACE_12);
        addView(titleView, titleLp);

        actionButton = theme.text(AppTokens.TEXT_BODY, theme.onBrand, AppTheme.Weight.MEDIUM);
        actionButton.setGravity(Gravity.CENTER);
        actionButton.setMinimumHeight(theme.dp(44f));
        actionButton.setPadding(theme.dp(24f), theme.dp(10f), theme.dp(24f), theme.dp(10f));
        GradientDrawable ctaBg = theme.gradient(theme.brand, theme.aiGlowMid, AppTokens.RADIUS_PILL);
        actionButton.setBackground(theme.pressable(ctaBg, AppTokens.RADIUS_PILL));
        actionButton.setElevation(theme.dp(4f));
        actionButton.setOutlineSpotShadowColor(ColorUtils.setAlphaComponent(theme.brand, 0x38));
        actionButton.setVisibility(GONE);
        actionButton.setClickable(true);
        actionButton.setFocusable(true);
        AppMotion.attachPressFeedback(actionButton, AppTokens.PRESS_SCALE_PILL);
        LayoutParams ctaLp = new LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ctaLp.topMargin = theme.dp(AppTokens.SPACE_24);
        addView(actionButton, ctaLp);

        footnoteView = theme.text(AppTokens.TEXT_CAPTION, theme.text3);
        footnoteView.setGravity(Gravity.CENTER);
        footnoteView.setVisibility(GONE);
        LayoutParams footLp = new LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        footLp.topMargin = theme.dp(AppTokens.SPACE_16);
        addView(footnoteView, footLp);
    }

    public void setEmblem(@DrawableRes int iconRes, @ColorInt int iconTint, @ColorInt int glowColor) {
        if (iconRes == 0) {
            emblemHost.setVisibility(GONE);
            return;
        }
        emblemHost.setVisibility(VISIBLE);
        emblemIcon.setImageResource(iconRes);
        emblemIcon.setColorFilter(iconTint, PorterDuff.Mode.SRC_IN);
        auraGlow.setBackground(theme.radialGlow(
                ColorUtils.setAlphaComponent(glowColor, theme.dark ? 0x3A : 0x1E), 152f));
        radarPulse.setColor(glowColor);
    }

    public void setRadarActive(boolean active) {
        radarPulse.setActive(active);
    }

    public void setTitle(@StringRes int titleRes) {
        titleView.setText(titleRes);
    }

    public void setAction(@StringRes int labelRes, @Nullable OnClickListener listener) {
        boolean animate = isAttachedToWindow() && isLaidOut();
        if (labelRes == 0 || listener == null) {
            actionButton.setOnClickListener(null);
            HeightRevealAnimator.setExpanded(actionButton, false, animate);
        } else {
            actionButton.setText(labelRes);
            actionButton.setOnClickListener(listener);
            HeightRevealAnimator.setExpanded(actionButton, true, animate);
        }
    }

    public void setFootnote(@StringRes int footnoteRes) {
        boolean animate = isAttachedToWindow() && isLaidOut();
        if (footnoteRes == 0) {
            HeightRevealAnimator.setExpanded(footnoteView, false, animate);
        } else {
            footnoteView.setText(footnoteRes);
            HeightRevealAnimator.setExpanded(footnoteView, true, animate);
        }
    }

    public void playEntranceOnce() {
        if (animated) {
            return;
        }
        animated = true;
        AppMotion.staggerEntrance(
                List.of(emblemHost, titleView, actionButton, footnoteView),
                14f,
                55L);
    }
}
