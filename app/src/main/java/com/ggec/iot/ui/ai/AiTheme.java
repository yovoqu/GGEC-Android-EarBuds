package com.ggec.iot.ui.ai;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.ColorInt;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.core.graphics.ColorUtils;

import com.ggec.iot.ui.design.AppTheme;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.DesignPrimitives;

/**
 * AI 界面的视觉令牌与视图工厂（由统一底层 {@link AppTheme} 驱动）。
 *
 * <p>普通 AI 页面（对话、历史、设置）跟随系统深浅色；
 * 实时语音通话通过 {@link #immersive(Context)} 进入沉浸黑曜石光场模式。</p>
 */
public final class AiTheme {

    public enum Weight {
        REGULAR,
        MEDIUM,
        BOLD
    }

    // ---- 间距 ----
    public static final float SPACE_XS = AppTokens.SPACE_4;
    public static final float SPACE_S = AppTokens.SPACE_8;
    public static final float SPACE_M = AppTokens.SPACE_12;
    public static final float SPACE_L = AppTokens.SPACE_16;
    public static final float SPACE_XL = AppTokens.SPACE_24;

    // ---- 圆角 ----
    public static final float RADIUS_FIELD = AppTokens.RADIUS_XL;
    public static final float RADIUS_SHEET = AppTokens.RADIUS_MD;
    public static final float RADIUS_ROW = AppTokens.RADIUS_SM;

    // ---- 字号 ----
    public static final float TEXT_CAPTION = AppTokens.TEXT_CAPTION;
    public static final float TEXT_SUBHEAD = AppTokens.TEXT_SUBHEAD;
    public static final float TEXT_BODY = AppTokens.TEXT_BODY;
    public static final float TEXT_TITLE = AppTokens.TEXT_TITLE;
    public static final float TEXT_HEADLINE = AppTokens.TEXT_HEADLINE;
    public static final float TEXT_DISPLAY = AppTokens.TEXT_DISPLAY;

    // ---- 尺寸 ----
    public static final float PAGE_INSET = AppTokens.PAGE_INSET;
    public static final float LIST_EDGE = AppTokens.LIST_EDGE;
    public static final float HEADER_HEIGHT = AppTokens.HEADER_HEIGHT;
    public static final float ROW_HEIGHT = AppTokens.ROW_HEIGHT;
    public static final float TOUCH_TARGET = AppTokens.TOUCH_TARGET;
    public static final float EMPTY_TOP = AppTokens.EMPTY_TOP;

    // ---- 动效时长 ----
    public static final long DURATION_XS = AppTokens.DURATION_XS;
    public static final long DURATION_S = AppTokens.DURATION_FAST;
    public static final long DURATION_M = AppTokens.DURATION_NORMAL;
    public static final long DURATION_L = AppTokens.DURATION_EMPHASIS;
    public static final long DURATION_SCROLL_SETTLE = AppTokens.DURATION_SCROLL_SETTLE;

    // ---- 字号补充 ----
    public static final float TEXT_CAPTION_LARGE = AppTokens.TEXT_CAPTION_LARGE;
    public static final float TEXT_SECTION = AppTokens.TEXT_SECTION;

    // ---- 媒体层 ----
    public static final int MEDIA_WHITE = AppTheme.MEDIA_WHITE;
    public static final int MEDIA_BLACK = AppTheme.MEDIA_BLACK;

    // ---- 输入区 ----
    public static final float COMPOSER_PAD = AppTokens.SPACE_10;
    public static final float INPUT_PAD = 12f;
    public static final float TEXT_INPUT = AppTokens.TEXT_INPUT;
    public static final float SEND_SIZE = 36f;
    public static final float SEND_GLYPH_PAD = 9f;
    public static final float SEND_MARGIN = 6f;
    public static final float SEND_RADIUS = 18f;

    // ---- 通话页 ----
    public static final int CALL_PAGE_DARK_TOP = DesignPrimitives.OBSIDIAN_TOP;
    public static final int CALL_PAGE_DARK_MID = DesignPrimitives.OBSIDIAN_MID;
    public static final int CALL_PAGE_DARK_BOTTOM = DesignPrimitives.OBSIDIAN_BOTTOM;
    public static final int HANGUP_START = DesignPrimitives.CALL_HANGUP_START;
    public static final int HANGUP_END = DesignPrimitives.CALL_HANGUP_END;
    public static final int CALL_START = DesignPrimitives.CALL_START_START;
    public static final int CALL_END = DesignPrimitives.CALL_START_END;

    /** 声场配色按语义阶段取，不按调用点各写一份色值。 */
    public enum CallPhase {
        CONNECTING,
        LISTENING,
        THINKING,
        SPEAKING
    }

    public record CallPalette(@ColorInt int colorA, @ColorInt int colorB,
                              @ColorInt int colorC, @ColorInt int auraGlow) {
    }

    public final AppTheme base;
    public final Context context;
    public final float density;
    public final boolean dark;

    public boolean isDark() {
        return dark;
    }

    @ColorInt public final int page;
    @ColorInt public final int card;
    @ColorInt public final int cardElevated;
    @ColorInt public final int cardStroke;
    @ColorInt public final int glass;
    @ColorInt public final int glassStroke;
    @ColorInt public final int fill;
    @ColorInt public final int text1;
    @ColorInt public final int text2;
    @ColorInt public final int text3;
    @ColorInt public final int hint;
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
    @ColorInt public final int aiGlowStart;
    @ColorInt public final int aiGlowMid;
    @ColorInt public final int aiGlowEnd;
    @ColorInt public final int aiAmbientTop;
    @ColorInt public final int aiAmbientSoft;

    private AiTheme(@NonNull AppTheme base) {
        this.base = base;
        this.context = base.context;
        this.density = base.density;
        this.dark = base.dark;
        this.page = base.page;
        this.card = base.surface;
        this.cardElevated = base.surfaceElevated;
        this.cardStroke = base.stroke;
        this.glass = base.surfaceGlass;
        this.glassStroke = base.strokeGlass;
        this.fill = base.surfaceSubtle;
        this.text1 = base.text1;
        this.text2 = base.text2;
        this.text3 = base.text3;
        this.hint = base.hint;
        this.brand = base.brand;
        this.brandSoft = base.brandSoft;
        this.brandBorder = base.brandBorder;
        this.onBrand = base.onBrand;
        this.divider = base.divider;
        this.alert = base.alert;
        this.alertSoft = base.alertSoft;
        this.warning = base.warning;
        this.warningSoft = base.warningSoft;
        this.confirm = base.confirm;
        this.confirmSoft = base.confirmSoft;
        this.code = base.code;
        this.aiGlowStart = base.aiGlowStart;
        this.aiGlowMid = base.aiGlowMid;
        this.aiGlowEnd = base.aiGlowEnd;
        this.aiAmbientTop = base.aiAmbientTop;
        this.aiAmbientSoft = base.aiAmbientSoft;
    }

    @NonNull
    public static AiTheme of(@NonNull Context context) {
        return new AiTheme(AppTheme.of(context));
    }

    /** 实时语音通话沉浸黑曜石深空主题（不随浅色系统退化为惨白灰底）。 */
    @NonNull
    public static AiTheme immersive(@NonNull Context context) {
        return new AiTheme(AppTheme.immersiveDark(context));
    }

    public int dp(float value) {
        return base.dp(value);
    }

    public float dpf(float value) {
        return base.dpf(value);
    }

    /** 通话页三段深空极光渐变背景。 */
    @NonNull
    public int[] callPageStops() {
        return dark
                ? new int[]{CALL_PAGE_DARK_TOP, CALL_PAGE_DARK_MID, CALL_PAGE_DARK_BOTTOM}
                : new int[]{page, ColorUtils.blendARGB(page, MEDIA_WHITE, 0.4f), page};
    }

    /** 语音声场四个阶段的配色（含光晕）。 */
    @NonNull
    public CallPalette callPalette(@NonNull CallPhase phase) {
        return switch (phase) {
            case LISTENING -> new CallPalette(
                    dark ? DesignPrimitives.CALL_LISTEN_DARK_A : DesignPrimitives.CALL_LISTEN_LIGHT_A,
                    dark ? DesignPrimitives.CALL_LISTEN_DARK_B : DesignPrimitives.CALL_LISTEN_LIGHT_B,
                    dark ? DesignPrimitives.CALL_LISTEN_DARK_C : DesignPrimitives.CALL_LISTEN_LIGHT_C,
                    dark ? DesignPrimitives.CALL_LISTEN_DARK_GLOW : DesignPrimitives.CALL_LISTEN_LIGHT_GLOW);
            case SPEAKING -> new CallPalette(
                    dark ? DesignPrimitives.CALL_SPEAK_DARK_A : DesignPrimitives.CALL_SPEAK_LIGHT_A,
                    dark ? DesignPrimitives.CALL_SPEAK_DARK_B : DesignPrimitives.CALL_SPEAK_LIGHT_B,
                    dark ? DesignPrimitives.CALL_SPEAK_DARK_C : DesignPrimitives.CALL_SPEAK_LIGHT_C,
                    dark ? DesignPrimitives.CALL_SPEAK_DARK_GLOW : DesignPrimitives.CALL_SPEAK_LIGHT_GLOW);
            case THINKING -> new CallPalette(
                    dark ? DesignPrimitives.CALL_THINK_DARK_A : DesignPrimitives.CALL_THINK_LIGHT_A,
                    dark ? DesignPrimitives.CALL_THINK_DARK_B : DesignPrimitives.CALL_THINK_LIGHT_B,
                    dark ? DesignPrimitives.CALL_THINK_DARK_C : DesignPrimitives.CALL_THINK_LIGHT_C,
                    dark ? DesignPrimitives.CALL_THINK_DARK_GLOW : DesignPrimitives.CALL_THINK_LIGHT_GLOW);
            case CONNECTING -> new CallPalette(
                    dark ? DesignPrimitives.CALL_CONNECT_DARK_A : DesignPrimitives.CALL_CONNECT_LIGHT_A,
                    dark ? DesignPrimitives.CALL_CONNECT_DARK_B : DesignPrimitives.CALL_CONNECT_LIGHT_B,
                    dark ? DesignPrimitives.CALL_CONNECT_DARK_C : DesignPrimitives.CALL_CONNECT_LIGHT_C,
                    dark ? DesignPrimitives.CALL_CONNECT_DARK_GLOW : DesignPrimitives.CALL_CONNECT_LIGHT_GLOW);
        };
    }

    // ---- 文本与图标 ----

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

    // ---- 背景 ----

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
    public GradientDrawable glassSurface(float radiusDp) {
        return base.glassSurface(radiusDp);
    }

    @NonNull
    public GradientDrawable gradient(@ColorInt int start, @ColorInt int end, float radiusDp) {
        return base.gradient(start, end, radiusDp);
    }

    @NonNull
    public GradientDrawable gradientStroke(@ColorInt int start, @ColorInt int end, float radiusDp,
                                           @ColorInt int stroke, float strokeDp) {
        return base.gradientStroke(start, end, radiusDp, stroke, strokeDp);
    }

    @NonNull
    public GradientDrawable radialGlow(@ColorInt int centerColor, float sizeDp) {
        return base.radialGlow(centerColor, sizeDp);
    }

    @NonNull
    public GradientDrawable corners(@ColorInt int color, float topLeft, float topRight,
                                    float bottomRight, float bottomLeft) {
        return base.corners(color, topLeft, topRight, bottomRight, bottomLeft);
    }

    @NonNull
    public GradientDrawable circle(@ColorInt int color) {
        return base.circle(color);
    }

    @NonNull
    public GradientDrawable ring(@ColorInt int color, float strokeDp) {
        return base.ring(color, strokeDp);
    }

    @NonNull
    public Drawable pressable(@NonNull Drawable content, float radiusDp) {
        return base.pressable(content, radiusDp);
    }

    @NonNull
    public Drawable pressable(float radiusDp) {
        return base.pressable(radiusDp);
    }
}
