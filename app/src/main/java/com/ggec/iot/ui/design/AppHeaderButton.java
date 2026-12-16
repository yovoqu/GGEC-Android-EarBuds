package com.ggec.iot.ui.design;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.MotionEvent;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;

import androidx.annotation.ColorInt;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.widget.AppCompatImageView;

/**
 * 全应用统一标题栏圆形微质感按键（40dp 触控区，带轻弹按压缩放与镜面细描边）。
 */
public class AppHeaderButton extends AppCompatImageView {

    public enum Style {
        /** 常规表面按键（返回、历史、更多、添加） */
        NEUTRAL,
        /** 品牌强调按键（语音通话入口等） */
        BRAND,
        /** 沉浸玻璃态按键（AI 语音通话深空页头） */
        GLASS,
        /** 双态开关按键（字幕开关等） */
        TOGGLE
    }

    public static final float DEFAULT_SIZE_DP = AppTokens.HEADER_BUTTON_SIZE;
    public static final float DEFAULT_PADDING_DP = 10f;
    private static final float BORDER_NORMAL_DP = 1f;
    private static final float BORDER_ACTIVE_DP = 1.25f;

    private final AppTheme theme;
    private Style style;
    private boolean active;
    @Nullable
    private Integer customIconTint;

    public AppHeaderButton(@NonNull Context context) {
        this(context, AppTheme.of(context), Style.NEUTRAL);
    }

    public AppHeaderButton(@NonNull Context context, @NonNull AppTheme theme, @NonNull Style style) {
        super(context);
        this.theme = theme;
        this.style = style;
        setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        int pad = theme.dp(DEFAULT_PADDING_DP);
        setPadding(pad, pad, pad, pad);
        setClickable(true);
        setFocusable(true);
        updateVisualState();
    }

    @NonNull
    public AppHeaderButton icon(@DrawableRes int iconRes) {
        setImageResource(iconRes);
        return this;
    }

    @NonNull
    public AppHeaderButton contentDesc(@NonNull CharSequence desc) {
        setContentDescription(desc);
        return this;
    }

    @NonNull
    public AppHeaderButton contentDesc(@StringRes int descRes) {
        setContentDescription(getContext().getString(descRes));
        return this;
    }

    @NonNull
    public AppHeaderButton onClick(@Nullable OnClickListener listener) {
        setOnClickListener(listener);
        return this;
    }

    @NonNull
    public AppHeaderButton style(@NonNull Style next) {
        if (this.style != next) {
            this.style = next;
            updateVisualState();
        }
        return this;
    }

    public void setActive(boolean active) {
        if (this.active != active) {
            this.active = active;
            updateVisualState();
        }
    }

    public boolean isActive() {
        return active;
    }

    public void setCustomIconTint(@Nullable @ColorInt Integer tint) {
        this.customIconTint = tint;
        updateVisualState();
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (isEnabled()) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> animate().scaleX(0.92f).scaleY(0.92f)
                        .setDuration(AppTokens.DURATION_XS).start();
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                        animate().scaleX(1f).scaleY(1f).setDuration(AppTokens.DURATION_FAST).start();
                default -> {
                }
            }
        }
        return super.onTouchEvent(event);
    }

    private void updateVisualState() {
        GradientDrawable bg;
        int iconTint;
        if (style == Style.TOGGLE && active) {
            bg = theme.circleStroke(theme.brandSoft, theme.brand, BORDER_ACTIVE_DP);
            iconTint = theme.brand;
        } else if (style == Style.GLASS) {
            bg = theme.circleStroke(theme.surfaceGlass, theme.strokeGlass, BORDER_NORMAL_DP);
            iconTint = theme.text1;
        } else if (style == Style.BRAND) {
            bg = theme.circleStroke(theme.brandSoft, theme.brandBorder, BORDER_NORMAL_DP);
            iconTint = theme.brand;
        } else {
            bg = theme.circleStroke(theme.surfaceElevated, theme.stroke, BORDER_NORMAL_DP);
            iconTint = style == Style.TOGGLE ? theme.text2 : theme.text1;
        }
        if (customIconTint != null) {
            iconTint = customIconTint;
        }
        setColorFilter(iconTint);
        setBackground(theme.pressableCircle(bg));
    }

    @NonNull
    public LinearLayout.LayoutParams createLinearLayoutParams() {
        int sizePx = theme.dp(DEFAULT_SIZE_DP);
        return new LinearLayout.LayoutParams(sizePx, sizePx);
    }

    @NonNull
    public RelativeLayout.LayoutParams createRelativeLayoutParams() {
        int sizePx = theme.dp(DEFAULT_SIZE_DP);
        return new RelativeLayout.LayoutParams(sizePx, sizePx);
    }

    @NonNull
    public ViewGroup.LayoutParams createLayoutParams() {
        int sizePx = theme.dp(DEFAULT_SIZE_DP);
        return new ViewGroup.LayoutParams(sizePx, sizePx);
    }
}
