package com.ggec.iot.ui.device;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.ColorInt;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;

import com.ggec.iot.ui.design.AppTheme;
import com.ggec.iot.ui.design.AppTokens;

/**
 * 设备模块视觉令牌：由全应用统一底层 {@link AppTheme} 驱动，与 AI 模块共享同一套设计阶梯与色彩语义。
 */
public final class DeviceTheme {

    public enum Weight {
        REGULAR,
        MEDIUM,
        BOLD
    }

    public static final float SPACE_XS = AppTokens.SPACE_4;
    public static final float SPACE_S = AppTokens.SPACE_8;
    public static final float SPACE_M = AppTokens.SPACE_12;
    public static final float SPACE_L = AppTokens.SPACE_16;
    public static final float SPACE_XL = AppTokens.SPACE_24;

    public static final float LINE_SPACING_EXTRA = 5f;
    public static final float STATUS_DOT = 8f;

    public static final float RADIUS_FIELD = AppTokens.RADIUS_XL;
    public static final float RADIUS_SHEET = AppTokens.RADIUS_MD;
    public static final float RADIUS_ROW = AppTokens.RADIUS_SM;

    public static final float TEXT_CAPTION = AppTokens.TEXT_CAPTION;
    public static final float TEXT_SUBHEAD = AppTokens.TEXT_SUBHEAD;
    public static final float TEXT_CALLOUT = AppTokens.TEXT_CALLOUT;
    public static final float TEXT_BODY = AppTokens.TEXT_BODY;
    public static final float TEXT_TITLE = AppTokens.TEXT_TITLE;
    public static final float TEXT_HEADLINE = AppTokens.TEXT_HEADLINE;

    public static final float PAGE_INSET = AppTokens.PAGE_INSET;
    public static final float LIST_EDGE = AppTokens.LIST_EDGE;
    public static final float HEADER_HEIGHT = AppTokens.HEADER_HEIGHT;
    public static final int CONNECTED_GREEN = 0xFF22C55E;
    public static final float ROW_HEIGHT = AppTokens.ROW_HEIGHT;
    public static final float TOUCH_TARGET = AppTokens.TOUCH_TARGET;
    public static final float EMPTY_TOP = AppTokens.EMPTY_TOP;

    public static final float SCAN_CARD_MIN_HEIGHT = 76f;
    public static final float SCAN_ICON_BOX = 40f;
    public static final float SCAN_ICON = 20f;
    public static final float SCAN_CHEVRON = 16f;
    public static final float SCAN_INDICATOR_SIZE = 32f;
    public static final float SCAN_SUBTITLE_GAP = 2f;
    public static final float PRIMARY_ACTION_HEIGHT = AppTokens.PRIMARY_ACTION_HEIGHT;

    // ---- 设备首页：概览区（主图 + 电量）与分组列表 ----
    public static final float HERO_RADIUS = AppTokens.RADIUS_HERO;
    public static final float HERO_IMAGE_HEIGHT = 176f;
    public static final float HERO_IMAGE_RADIUS = 18f;
    public static final float BATTERY_GLYPH_WIDTH = 28f;
    public static final float BATTERY_GLYPH_HEIGHT = 14f;
    public static final float GROUP_RADIUS = AppTokens.RADIUS_LG;
    public static final float ROW_ICON_BOX = 38f;
    public static final float ROW_ICON = 20f;
    public static final float ROW_MIN_HEIGHT = 64f;
    public static final float ROW_TEXT_INSET = 17f;

    // ---- 公共卡片 ----
    public static final float CARD_RADIUS = AppTokens.RADIUS_LG;
    public static final float CARD_MIN_HEIGHT = 76f;
    public static final float CARD_PADDING_H = AppTokens.SPACE_16;
    public static final float CARD_PADDING_V = AppTokens.SPACE_16;
    public static final float CARD_ICON = 24f;
    public static final float CARD_TRAILING_GAP = AppTokens.SPACE_8;
    public static final float CARD_GAP = AppTokens.SPACE_12;

    public final AppTheme base;
    public final Context context;
    public final float density;
    public final boolean dark;

    @ColorInt public final int page;
    @ColorInt public final int card;
    @ColorInt public final int cardStroke;
    @ColorInt public final int fill;
    @ColorInt public final int text1;
    @ColorInt public final int text2;
    @ColorInt public final int text3;
    @ColorInt public final int hint;
    @ColorInt public final int brand;
    @ColorInt public final int brandSoft;
    @ColorInt public final int onBrand;
    @ColorInt public final int divider;
    @ColorInt public final int alert;
    @ColorInt public final int alertSoft;
    @ColorInt public final int confirm;
    @ColorInt public final int heroTop;

    private DeviceTheme(@NonNull AppTheme base) {
        this.base = base;
        this.context = base.context;
        this.density = base.density;
        this.dark = base.dark;
        this.page = base.page;
        this.card = base.surface;
        this.cardStroke = base.stroke;
        this.fill = base.surfaceSubtle;
        this.text1 = base.text1;
        this.text2 = base.text2;
        this.text3 = base.text3;
        this.hint = base.hint;
        this.brand = base.brand;
        this.brandSoft = base.brandSoft;
        this.onBrand = base.onBrand;
        this.divider = base.divider;
        this.alert = base.alert;
        this.alertSoft = base.alertSoft;
        this.confirm = base.confirm;
        this.heroTop = base.heroTop;
    }

    @NonNull
    public static DeviceTheme of(@NonNull Context context) {
        return new DeviceTheme(AppTheme.of(context));
    }

    public int dp(float value) {
        return base.dp(value);
    }

    public float dpf(float value) {
        return base.dpf(value);
    }

    @NonNull
    public TextView text(float sp, @ColorInt int color) {
        return base.text(sp, color, AppTheme.Weight.REGULAR);
    }

    @NonNull
    public TextView text(float sp, @ColorInt int color, @NonNull Weight weight) {
        AppTheme.Weight mapped = switch (weight) {
            case MEDIUM -> AppTheme.Weight.MEDIUM;
            case BOLD -> AppTheme.Weight.BOLD;
            case REGULAR -> AppTheme.Weight.REGULAR;
        };
        return base.text(sp, color, mapped);
    }

    @NonNull
    public ImageView icon(@DrawableRes int resource, @ColorInt int tint) {
        return base.icon(resource, tint);
    }

    @NonNull
    public ImageView iconButton(@DrawableRes int resource, @ColorInt int tint,
                                float sizeDp, float iconPaddingDp, @NonNull CharSequence description) {
        return base.iconButton(resource, tint, sizeDp, iconPaddingDp, description);
    }

    @NonNull
    public GradientDrawable rounded(@ColorInt int color, float radiusDp) {
        return base.rounded(color, radiusDp);
    }

    @NonNull
    public GradientDrawable roundedStroke(@ColorInt int color, float radiusDp,
                                          @ColorInt int stroke, float strokeDp) {
        return base.roundedStroke(color, radiusDp, stroke, strokeDp);
    }

    @NonNull
    public GradientDrawable roundedGradient(@ColorInt int top, @ColorInt int bottom, float radiusDp) {
        return base.gradientVertical(top, bottom, radiusDp);
    }

    @NonNull
    public GradientDrawable radialGlow(@ColorInt int centerColor, float sizeDp) {
        return base.radialGlow(centerColor, sizeDp);
    }

    @NonNull
    public GradientDrawable circle(@ColorInt int color) {
        return base.circle(color);
    }

    @NonNull
    public Drawable pressable(float radiusDp) {
        return base.pressable(radiusDp);
    }
}
