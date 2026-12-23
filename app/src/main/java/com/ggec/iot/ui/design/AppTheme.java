package com.ggec.iot.ui.design;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.PorterDuff;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.util.TypedValue;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.ColorInt;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.core.graphics.ColorUtils;

import com.yohu.youi.api.theme.YoColors;
import com.yohu.youi.api.theme.YoFonts;

/**
 * Tier 2 — Semantic Theme（全应用统一语义视觉快照，基于 {@link DesignPrimitives} 与 {@link YoColors}）。
 *
 * <p>标准页面跟随系统深浅色；沉浸式场景（如 AI 实时语音通话）经 {@link #immersiveDark(Context)}
 * 进入黑曜石极光深空模式。全应用共用同一套语义槽位、6 级 Elevation 与表面工厂。</p>
 */
public final class AppTheme {

    public enum Weight {
        REGULAR,
        MEDIUM,
        BOLD
    }

    public static final int MEDIA_WHITE = DesignPrimitives.WHITE;
    public static final int MEDIA_BLACK = DesignPrimitives.BLACK;

    public final Context context;
    public final float density;
    public final boolean dark;
    public final boolean immersive;

    // ---- 表面层级 ----
    @ColorInt public final int page;
    @ColorInt public final int surface;
    @ColorInt public final int surfaceElevated;
    @ColorInt public final int surfaceSubtle;
    @ColorInt public final int surfaceTile;
    @ColorInt public final int surfaceGlass;
    @ColorInt public final int pillElevated;
    @ColorInt public final int stroke;
    @ColorInt public final int strokeStrong;
    @ColorInt public final int strokeGlass;

    // ---- 文本层级 ----
    @ColorInt public final int text1;
    @ColorInt public final int text2;
    @ColorInt public final int text3;
    @ColorInt public final int hint;

    // ---- 品牌与语义色 ----
    @ColorInt public final int brand;
    @ColorInt public final int brandSoft;
    @ColorInt public final int brandBorder;
    @ColorInt public final int onBrand;
    @ColorInt public final int divider;
    @ColorInt public final int alert;
    @ColorInt public final int alertSoft;
    @ColorInt public final int warning;
    @ColorInt public final int warningSoft;
    @ColorInt public final int confirm;
    @ColorInt public final int confirmSoft;
    @ColorInt public final int code;
    @ColorInt public final int ripple;
    @ColorInt public final int rippleOnAccent;
    @ColorInt public final int rippleOnAlert;

    // ---- AI 光感极光色阶 ----
    @ColorInt public final int aiGlowStart;
    @ColorInt public final int aiGlowMid;
    @ColorInt public final int aiGlowEnd;
    @ColorInt public final int aiAmbientTop;
    @ColorInt public final int aiAmbientSoft;
    @ColorInt public final int idleAura;
    @ColorInt public final int heroTop;

    private AppTheme(@NonNull Context context, boolean forceImmersiveDark) {
        this.context = context;
        this.density = context.getResources().getDisplayMetrics().density;
        this.immersive = forceImmersiveDark;
        this.rippleOnAccent = DesignPrimitives.RIPPLE_ON_ACCENT;
        this.rippleOnAlert = DesignPrimitives.RIPPLE_ON_ALERT;
        this.idleAura = DesignPrimitives.OBSIDIAN_IDLE_AURA;

        if (forceImmersiveDark) {
            this.dark = true;
            this.page = DesignPrimitives.OBSIDIAN_PAGE;
            this.surface = DesignPrimitives.OBSIDIAN_SURFACE;
            this.surfaceElevated = DesignPrimitives.OBSIDIAN_SURFACE_ELEVATED;
            this.surfaceSubtle = ColorUtils.setAlphaComponent(MEDIA_WHITE, 0x14);
            this.surfaceTile = ColorUtils.setAlphaComponent(MEDIA_WHITE, 0x0E);
            this.surfaceGlass = ColorUtils.setAlphaComponent(DesignPrimitives.OBSIDIAN_GLASS_BASE, 0xCC);
            this.pillElevated = DesignPrimitives.OBSIDIAN_PILL_ELEVATED;
            this.text1 = DesignPrimitives.OBSIDIAN_TEXT_1;
            this.text2 = DesignPrimitives.OBSIDIAN_TEXT_2;
            this.text3 = DesignPrimitives.OBSIDIAN_TEXT_3;
            this.hint = DesignPrimitives.OBSIDIAN_HINT;
            this.brand = DesignPrimitives.OBSIDIAN_BRAND;
            this.onBrand = MEDIA_WHITE;
            this.divider = ColorUtils.setAlphaComponent(MEDIA_WHITE, 0x16);
            this.alert = DesignPrimitives.OBSIDIAN_ALERT;
            this.warning = DesignPrimitives.OBSIDIAN_WARNING;
            this.confirm = DesignPrimitives.OBSIDIAN_CONFIRM;
            this.ripple = ColorUtils.setAlphaComponent(MEDIA_WHITE, 0x24);
            this.stroke = ColorUtils.setAlphaComponent(MEDIA_WHITE, 0x1A);
            this.strokeStrong = ColorUtils.setAlphaComponent(MEDIA_WHITE, 0x2E);
            this.strokeGlass = ColorUtils.setAlphaComponent(MEDIA_WHITE, 0x24);
            this.brandSoft = ColorUtils.setAlphaComponent(brand, 0x2E);
            this.brandBorder = ColorUtils.setAlphaComponent(brand, 0x66);
            this.alertSoft = ColorUtils.setAlphaComponent(alert, 0x2A);
            this.warningSoft = ColorUtils.setAlphaComponent(warning, 0x2A);
            this.confirmSoft = ColorUtils.setAlphaComponent(confirm, 0x28);
            this.code = ColorUtils.setAlphaComponent(MEDIA_WHITE, 0x12);
            this.aiGlowStart = DesignPrimitives.AURORA_OBSIDIAN_START;
            this.aiGlowMid = DesignPrimitives.AURORA_OBSIDIAN_MID;
            this.aiGlowEnd = DesignPrimitives.AURORA_OBSIDIAN_END;
            this.aiAmbientTop = DesignPrimitives.OBSIDIAN_AMBIENT_TOP;
            this.aiAmbientSoft = ColorUtils.setAlphaComponent(aiGlowMid, 0x26);
            this.heroTop = ColorUtils.blendARGB(surface, brand, 0.22f);
        } else {
            YoColors colors = YoColors.of(context);
            this.dark = colors.isDark();
            this.page = dark ? DesignPrimitives.SAND_DARK_CANVAS : DesignPrimitives.SNOW_CANVAS;
            this.surface = dark ? DesignPrimitives.SAND_DARK_SURFACE : MEDIA_WHITE;
            this.surfaceElevated = dark
                    ? ColorUtils.blendARGB(surface, MEDIA_WHITE, 0.06f)
                    : MEDIA_WHITE;
            this.text1 = dark ? DesignPrimitives.MATTE_INK_DARK : DesignPrimitives.MATTE_INK_LIGHT;
            this.text2 = colors.textSecondary();
            this.text3 = colors.textTertiary();
            this.hint = colors.textQuaternary();
            this.brand = dark ? DesignPrimitives.APPLE_BLUE_DARK : DesignPrimitives.APPLE_BLUE_LIGHT;
            this.onBrand = MEDIA_WHITE;
            this.divider = dark ? DesignPrimitives.SAND_DARK_BORDER : DesignPrimitives.SNOW_BORDER;
            this.alert = colors.alert();
            this.warning = colors.warning();
            this.confirm = dark ? DesignPrimitives.ONLINE_EMERALD_DARK : DesignPrimitives.ONLINE_EMERALD_LIGHT;
            this.ripple = colors.ripple();
            this.surfaceSubtle = dark ? DesignPrimitives.SAND_DARK_TONAL : DesignPrimitives.SNOW_SURFACE_TONAL;
            this.surfaceTile = dark ? DesignPrimitives.SAND_DARK_TONAL : DesignPrimitives.SNOW_SURFACE_TONAL;
            this.surfaceGlass = dark
                    ? ColorUtils.setAlphaComponent(surfaceElevated, 0xDC)
                    : ColorUtils.setAlphaComponent(MEDIA_WHITE, 0xEB);
            this.pillElevated = dark
                    ? DesignPrimitives.OBSIDIAN_PILL_ELEVATED
                    : DesignPrimitives.SNOW_PILL_ELEVATED;
            this.stroke = dark ? DesignPrimitives.SAND_DARK_BORDER : DesignPrimitives.SNOW_BORDER;
            this.strokeStrong = ColorUtils.setAlphaComponent(text1, dark ? 0x2E : 0x1A);
            this.strokeGlass = dark
                    ? ColorUtils.setAlphaComponent(MEDIA_WHITE, 0x1E)
                    : ColorUtils.setAlphaComponent(text1, 0x12);
            this.brandSoft = ColorUtils.setAlphaComponent(brand, dark ? 0x2E : 0x14);
            this.brandBorder = ColorUtils.setAlphaComponent(brand, dark ? 0x5E : 0x38);
            this.alertSoft = ColorUtils.setAlphaComponent(alert, dark ? 0x2E : 0x14);
            this.warningSoft = ColorUtils.setAlphaComponent(warning, dark ? 0x2E : 0x18);
            this.confirmSoft = ColorUtils.setAlphaComponent(confirm, dark ? 0x2A : 0x16);
            this.code = ColorUtils.setAlphaComponent(text1, dark ? 0x20 : 0x09);
            this.aiGlowStart = dark ? DesignPrimitives.AURORA_DARK_START : DesignPrimitives.AURORA_LIGHT_START;
            this.aiGlowMid = dark ? DesignPrimitives.AURORA_DARK_MID : DesignPrimitives.AURORA_LIGHT_MID;
            this.aiGlowEnd = dark ? DesignPrimitives.AURORA_DARK_END : DesignPrimitives.AURORA_LIGHT_END;
            this.aiAmbientTop = dark
                    ? ColorUtils.blendARGB(page, aiGlowMid, 0.16f)
                    : ColorUtils.blendARGB(page, aiGlowMid, 0.06f);
            this.aiAmbientSoft = ColorUtils.setAlphaComponent(aiGlowMid, dark ? 0x24 : 0x12);
            this.heroTop = ColorUtils.blendARGB(surface, brand, dark ? 0.22f : 0.09f);
        }
    }

    @NonNull
    public static AppTheme of(@NonNull Context context) {
        return new AppTheme(context, false);
    }

    @NonNull
    public static AppTheme immersiveDark(@NonNull Context context) {
        return new AppTheme(context, true);
    }

    public int dp(float value) {
        return Math.round(value * density);
    }

    public float dpf(float value) {
        return value * density;
    }

    // ---- 文本与图标工厂 ----

    @NonNull
    public TextView text(float sp, @ColorInt int color) {
        return text(sp, color, Weight.REGULAR);
    }

    @NonNull
    public TextView text(float sp, @ColorInt int color, @NonNull Weight weight) {
        TextView view = new TextView(context);
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        view.setTextColor(color);
        view.setIncludeFontPadding(false);
        switch (weight) {
            case MEDIUM -> YoFonts.applyMedium(view);
            case BOLD -> YoFonts.applyBold(view);
            default -> YoFonts.applyRegular(view);
        }
        return view;
    }

    @NonNull
    public ImageView icon(@DrawableRes int resource, @ColorInt int tint) {
        ImageView view = new ImageView(context);
        view.setImageResource(resource);
        view.setColorFilter(tint, PorterDuff.Mode.SRC_IN);
        view.setScaleType(ImageView.ScaleType.FIT_CENTER);
        return view;
    }

    @NonNull
    public ImageView iconButton(@DrawableRes int resource, @ColorInt int tint,
                                float sizeDp, float iconPaddingDp, @NonNull CharSequence description) {
        ImageView button = icon(resource, tint);
        int pad = dp(iconPaddingDp);
        button.setPadding(pad, pad, pad, pad);
        button.setBackground(pressableCircle());
        button.setContentDescription(description);
        button.setLayoutParams(new LinearLayout.LayoutParams(dp(sizeDp), dp(sizeDp)));
        return button;
    }

    // ---- 表面与形状工厂 ----

    @NonNull
    public GradientDrawable rounded(@ColorInt int color, float radiusDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadius(dpf(radiusDp));
        return drawable;
    }

    @NonNull
    public GradientDrawable roundedStroke(@ColorInt int color, float radiusDp,
                                          @ColorInt int strokeColor, float strokeDp) {
        GradientDrawable drawable = rounded(color, radiusDp);
        drawable.setStroke(Math.max(1, dp(strokeDp)), strokeColor);
        return drawable;
    }

    @NonNull
    public GradientDrawable glassSurface(float radiusDp) {
        return roundedStroke(surfaceGlass, radiusDp, strokeGlass, 1f);
    }

    @NonNull
    public GradientDrawable gradient(@ColorInt int start, @ColorInt int end, float radiusDp) {
        GradientDrawable drawable = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR, new int[]{start, end});
        drawable.setCornerRadius(dpf(radiusDp));
        return drawable;
    }

    @NonNull
    public GradientDrawable gradientVertical(@ColorInt int top, @ColorInt int bottom, float radiusDp) {
        GradientDrawable drawable = new GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM, new int[]{top, bottom});
        drawable.setCornerRadius(dpf(radiusDp));
        return drawable;
    }

    @NonNull
    public GradientDrawable gradientStroke(@ColorInt int start, @ColorInt int end, float radiusDp,
                                           @ColorInt int strokeColor, float strokeDp) {
        GradientDrawable drawable = gradient(start, end, radiusDp);
        drawable.setStroke(Math.max(1, dp(strokeDp)), strokeColor);
        return drawable;
    }

    @NonNull
    public GradientDrawable radialGlow(@ColorInt int centerColor, float sizeDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.OVAL);
        drawable.setGradientType(GradientDrawable.RADIAL_GRADIENT);
        drawable.setGradientRadius(dpf(sizeDp) * 0.5f);
        drawable.setGradientCenter(0.5f, 0.5f);
        drawable.setColors(new int[]{centerColor, centerColor & 0x00FFFFFF});
        return drawable;
    }

    @NonNull
    public GradientDrawable corners(@ColorInt int color, float topLeft, float topRight,
                                    float bottomRight, float bottomLeft) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(color);
        drawable.setCornerRadii(new float[]{
                dpf(topLeft), dpf(topLeft), dpf(topRight), dpf(topRight),
                dpf(bottomRight), dpf(bottomRight), dpf(bottomLeft), dpf(bottomLeft)});
        return drawable;
    }

    @NonNull
    public GradientDrawable circle(@ColorInt int color) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.OVAL);
        drawable.setColor(color);
        return drawable;
    }

    @NonNull
    public GradientDrawable circleStroke(@ColorInt int color, @ColorInt int strokeColor, float strokeDp) {
        GradientDrawable drawable = circle(color);
        drawable.setStroke(Math.max(1, dp(strokeDp)), strokeColor);
        return drawable;
    }

    @NonNull
    public GradientDrawable ring(@ColorInt int color, float strokeDp) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.OVAL);
        drawable.setStroke(Math.max(1, dp(strokeDp)), color);
        return drawable;
    }

    @NonNull
    public Drawable pressable(@NonNull Drawable content, float radiusDp) {
        Drawable mask = rounded(MEDIA_WHITE, radiusDp);
        return new RippleDrawable(ColorStateList.valueOf(ripple), content, mask);
    }

    @NonNull
    public Drawable pressable(float radiusDp) {
        Drawable mask = rounded(MEDIA_WHITE, radiusDp);
        return new RippleDrawable(ColorStateList.valueOf(ripple), null, mask);
    }

    @NonNull
    public Drawable pressableCircle(@NonNull Drawable content) {
        GradientDrawable mask = circle(MEDIA_WHITE);
        return new RippleDrawable(ColorStateList.valueOf(ripple), content, mask);
    }

    @NonNull
    public Drawable pressableCircle() {
        GradientDrawable mask = circle(MEDIA_WHITE);
        return new RippleDrawable(ColorStateList.valueOf(ripple), null, mask);
    }
}
