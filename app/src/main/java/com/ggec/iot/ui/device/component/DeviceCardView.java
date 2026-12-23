package com.ggec.iot.ui.device.component;

import android.content.Context;
import android.graphics.PorterDuff;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.core.graphics.ColorUtils;

import com.ggec.iot.R;
import com.ggec.iot.ui.common.YoComponents;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.DesignPrimitives;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.device.DeviceTheme;
import com.yohu.youi.api.common.YoRipple;
import com.yohu.youi.api.controls.YoSwitch;

/**
 * 工业极简 Bento 卡片与分组列表行原语：
 * <ul>
 *   <li>{@link #entry}：瓷白 Bento 控制瓷砖（暖石方舱 + 单色 Lucide 1.8dp 图标 + 标题 + 轻右箭头）；</li>
 *   <li>{@link #spotlight}：深碳黑焦点卡（暖碳黑底 + 信号橙强调图标 + 瓷白粗体标题，用于 AI 核心入口）；</li>
 *   <li>{@link #insetRow}：分组列表内联行（无外框，由父容器统一提供圆角瓷白卡与 1px 暖石分隔线）。</li>
 * </ul>
 */
public final class DeviceCardView {

    public interface OnToggle {
        void onToggle(boolean checked);
    }

    private DeviceCardView() {
    }

    /** 瓷白 Bento 入口卡。 */
    @NonNull
    public static View entry(@NonNull Context context, @NonNull DeviceTheme theme,
                             @NonNull CharSequence label, @DrawableRes int iconRes,
                             @NonNull Runnable onClick) {
        LinearLayout card = baseCard(context, theme);
        card.setBackground(rippleBackground(context, theme));
        card.setClickable(true);
        card.setFocusable(true);
        card.setOnClickListener(v -> onClick.run());
        AppMotion.attachPressFeedback(card, AppTokens.PRESS_SCALE_CARD);

        card.addView(iconBadge(context, theme, iconRes, theme.base.surfaceTile, theme.text1),
                badgeParams(theme));
        card.addView(label(context, theme, label, theme.text1), labelParams());

        ImageView chevron = theme.icon(R.drawable.ic_ai_chevron_down, theme.hint);
        chevron.setRotation(-90f);
        LinearLayout.LayoutParams chevronLp = new LinearLayout.LayoutParams(
                theme.dp(14f), theme.dp(14f));
        chevronLp.setMarginStart(theme.dp(6f));
        card.addView(chevron, chevronLp);
        return card;
    }

    /** 深碳黑焦点卡（Signature Carbon Spotlight Card）：用于 AI 语音助手等核心差异化入口。 */
    @NonNull
    public static View spotlight(@NonNull Context context, @NonNull DeviceTheme theme,
                                 @NonNull CharSequence title, @DrawableRes int iconRes,
                                 @NonNull Runnable onClick) {
        int cardBg = theme.base.dark ? DesignPrimitives.SAND_DARK_SURFACE : DesignPrimitives.MATTE_INK_LIGHT;
        int fgColor = DesignPrimitives.MATTE_INK_DARK;
        int badgeBg = ColorUtils.setAlphaComponent(DesignPrimitives.WHITE, 0x14);
        int chevronColor = ColorUtils.setAlphaComponent(DesignPrimitives.WHITE, 0x70);

        LinearLayout card = baseCard(context, theme);
        card.setMinimumHeight(theme.dp(72f));
        GradientDrawable bg = theme.roundedStroke(
                cardBg, 20f,
                theme.base.dark ? theme.base.stroke : 0,
                theme.base.dark ? 1f : 0f);
        card.setBackground(theme.base.pressable(bg, 20f));
        card.setClickable(true);
        card.setFocusable(true);
        card.setOnClickListener(v -> onClick.run());
        AppMotion.attachPressFeedback(card, AppTokens.PRESS_SCALE_CARD);

        card.addView(iconBadge(context, theme, iconRes, badgeBg, theme.brand), badgeParams(theme));
        card.addView(label(context, theme, title, fgColor), labelParams());

        ImageView chevron = theme.icon(R.drawable.ic_ai_chevron_down, chevronColor);
        chevron.setRotation(-90f);
        LinearLayout.LayoutParams chevronLp = new LinearLayout.LayoutParams(
                theme.dp(14f), theme.dp(14f));
        chevronLp.setMarginStart(theme.dp(6f));
        card.addView(chevron, chevronLp);
        return card;
    }

    /** 分组列表内联行（用于「更多」等低频系统工具，收纳于单张圆角瓷白卡中）。 */
    @NonNull
    public static View insetRow(@NonNull Context context, @NonNull DeviceTheme theme,
                                @NonNull CharSequence title, @DrawableRes int iconRes,
                                @NonNull Runnable onClick) {
        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(theme.dp(56f));
        row.setPadding(theme.dp(16f), theme.dp(12f), theme.dp(16f), theme.dp(12f));
        row.setBackground(theme.base.pressable(0f));
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(v -> onClick.run());

        FrameLayout badge = new FrameLayout(context);
        badge.setBackground(theme.rounded(theme.base.surfaceTile, 10f));
        ImageView icon = new ImageView(context);
        icon.setImageResource(iconRes);
        icon.setColorFilter(theme.text1, PorterDuff.Mode.SRC_IN);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        badge.addView(icon, new FrameLayout.LayoutParams(
                theme.dp(18f), theme.dp(18f), Gravity.CENTER));
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
                theme.dp(34f), theme.dp(34f));
        badgeLp.setMarginEnd(theme.dp(12f));
        row.addView(badge, badgeLp);

        row.addView(label(context, theme, title, theme.text1), labelParams());

        ImageView chevron = theme.icon(R.drawable.ic_ai_chevron_down, theme.hint);
        chevron.setRotation(-90f);
        row.addView(chevron, new LinearLayout.LayoutParams(theme.dp(14f), theme.dp(14f)));
        return row;
    }

    /** 开关卡。{@code switch} 注册到 {@code components}，由调用方统一释放。 */
    @NonNull
    public static View toggle(@NonNull Context context, @NonNull DeviceTheme theme,
                              @NonNull YoComponents components, @NonNull CharSequence label,
                              @DrawableRes int iconRes, boolean checked, boolean enabled,
                              @NonNull OnToggle onToggle) {
        LinearLayout card = baseCard(context, theme);
        card.setBackground(theme.roundedStroke(theme.card, 20f, theme.base.stroke, 1f));
        card.addView(iconBadge(context, theme, iconRes, theme.base.surfaceTile, theme.text1),
                badgeParams(theme));
        card.addView(label(context, theme, label, theme.text1), labelParams());

        YoSwitch toggle = YoSwitch.create(context)
                .setChecked(checked)
                .setEnabled(enabled)
                .setOnCheckedChangeListener(onToggle::onToggle)
                .build();
        components.own(toggle::destroy);
        LinearLayout.LayoutParams toggleParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        toggleParams.leftMargin = DeviceInsets.gap(theme);
        card.addView(toggle.getView(), toggleParams);
        return card;
    }

    /** 可点击瓷白卡面（用于查找设备等自绘卡片）。 */
    @NonNull
    public static LinearLayout pressable(@NonNull Context context, @NonNull DeviceTheme theme) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setMinimumHeight(theme.dp(DeviceTheme.CARD_MIN_HEIGHT));
        int padH = DeviceInsets.cardInner(theme);
        int padV = theme.dp(DeviceTheme.CARD_PADDING_V);
        card.setPadding(padH, padV, padH, padV);
        card.setBackground(rippleBackground(context, theme));
        card.setClickable(true);
        card.setFocusable(true);
        AppMotion.attachPressFeedback(card, AppTokens.PRESS_SCALE_CARD);
        return card;
    }

    @NonNull
    private static FrameLayout iconBadge(@NonNull Context context,
                                         @NonNull DeviceTheme theme,
                                         @DrawableRes int iconRes,
                                         int bgColor,
                                         int tintColor) {
        FrameLayout box = new FrameLayout(context);
        box.setBackground(theme.rounded(bgColor, 12f));
        ImageView icon = new ImageView(context);
        icon.setImageResource(iconRes);
        icon.setColorFilter(tintColor, PorterDuff.Mode.SRC_IN);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        int iconPx = theme.dp(19f);
        box.addView(icon, new FrameLayout.LayoutParams(iconPx, iconPx, Gravity.CENTER));
        return box;
    }

    @NonNull
    private static LinearLayout.LayoutParams badgeParams(@NonNull DeviceTheme theme) {
        int boxPx = theme.dp(38f);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(boxPx, boxPx);
        params.setMarginEnd(theme.dp(12f));
        return params;
    }

    @NonNull
    private static LinearLayout baseCard(@NonNull Context context, @NonNull DeviceTheme theme) {
        LinearLayout card = new LinearLayout(context);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setMinimumHeight(theme.dp(66f));
        int padH = theme.dp(14f);
        int padV = theme.dp(13f);
        card.setPadding(padH, padV, padH, padV);
        return card;
    }

    @NonNull
    private static Drawable rippleBackground(@NonNull Context context, @NonNull DeviceTheme theme) {
        return YoRipple.create(context)
                .setCornerRadius(20f)
                .setBackgroundColor(theme.card)
                .setBorder(1f, theme.base.stroke)
                .build();
    }

    @NonNull
    private static TextView label(@NonNull Context context, @NonNull DeviceTheme theme,
                                  @NonNull CharSequence text, int color) {
        TextView label = theme.text(DeviceTheme.TEXT_SUBHEAD, color, DeviceTheme.Weight.MEDIUM);
        label.setText(text);
        label.setSingleLine(true);
        label.setEllipsize(TextUtils.TruncateAt.END);
        return label;
    }

    @NonNull
    private static LinearLayout.LayoutParams labelParams() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    }
}
