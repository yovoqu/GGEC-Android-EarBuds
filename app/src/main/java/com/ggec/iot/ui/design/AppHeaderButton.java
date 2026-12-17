package com.ggec.iot.ui.design;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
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

import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.AppMotionSpecs;
import com.ggec.iot.ui.design.motion.SurfaceEdgeAnimator;
import com.ggec.iot.ui.design.motion.SurfaceEdgeSpec;

/**
 * 全应用统一标题栏圆形微质感按键（40dp 触控区，带轻弹按压缩放与边缘平滑变形）。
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
    private int currentIconTint;
    private int targetIconTint;
    private boolean tintInitialized;
    @Nullable
    private ValueAnimator tintAnimator;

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
        GradientDrawable bgDrawable = theme.circleStroke(
                theme.surfaceElevated, theme.stroke, BORDER_NORMAL_DP);
        setBackground(theme.pressableCircle(bgDrawable));
        AppMotion.attachPressFeedback(this, AppTokens.PRESS_SCALE_BUTTON);
        updateVisualState(false);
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
            updateVisualState(isAttachedToWindow() && isLaidOut());
        }
        return this;
    }

    public void setActive(boolean active) {
        if (this.active != active) {
            this.active = active;
            updateVisualState(isAttachedToWindow() && isLaidOut());
        }
    }

    public boolean isActive() {
        return active;
    }

    public void setCustomIconTint(@Nullable @ColorInt Integer tint) {
        this.customIconTint = tint;
        updateVisualState(isAttachedToWindow() && isLaidOut());
    }

    @Override
    protected void onDetachedFromWindow() {
        if (tintAnimator != null) {
            tintAnimator.cancel();
            tintAnimator = null;
        }
        super.onDetachedFromWindow();
    }

    private void updateVisualState(boolean animate) {
        int fillColor;
        int strokeColor;
        float strokeWidthDp;
        int iconTint;
        if (style == Style.TOGGLE && active) {
            fillColor = theme.brandSoft;
            strokeColor = theme.brand;
            strokeWidthDp = BORDER_ACTIVE_DP;
            iconTint = theme.brand;
        } else if (style == Style.GLASS) {
            fillColor = theme.surfaceGlass;
            strokeColor = theme.strokeGlass;
            strokeWidthDp = BORDER_NORMAL_DP;
            iconTint = theme.text1;
        } else if (style == Style.BRAND) {
            fillColor = theme.brandSoft;
            strokeColor = theme.brandBorder;
            strokeWidthDp = BORDER_NORMAL_DP;
            iconTint = theme.brand;
        } else {
            fillColor = theme.surfaceElevated;
            strokeColor = theme.stroke;
            strokeWidthDp = BORDER_NORMAL_DP;
            iconTint = style == Style.TOGGLE ? theme.text2 : theme.text1;
        }
        if (customIconTint != null) {
            iconTint = customIconTint;
        }
        SurfaceEdgeSpec spec = SurfaceEdgeSpec.oval(
                fillColor, strokeColor, Math.max(1f, theme.dpf(strokeWidthDp)), 0f);
        SurfaceEdgeAnimator.apply(this, spec, animate, AppTokens.DURATION_EDGE);
        applyIconTint(iconTint, animate);
    }

    private void applyIconTint(@ColorInt int targetTint, boolean animate) {
        if (tintAnimator != null && tintAnimator.isRunning() && targetIconTint == targetTint) {
            return;
        }
        if (tintAnimator == null && tintInitialized && currentIconTint == targetTint) {
            return;
        }
        if (tintAnimator != null) {
            tintAnimator.cancel();
            tintAnimator = null;
        }
        targetIconTint = targetTint;
        if (!animate || !tintInitialized || currentIconTint == targetTint) {
            currentIconTint = targetTint;
            tintInitialized = true;
            setColorFilter(targetTint);
            return;
        }
        int startTint = currentIconTint;
        ValueAnimator animator = ValueAnimator.ofFloat(0f, 1f);
        animator.setDuration(AppTokens.DURATION_EDGE);
        animator.setInterpolator(AppMotionSpecs.Curves.STANDARD);
        final boolean[] cancelled = {false};
        animator.addUpdateListener(anim -> {
            float f = (float) anim.getAnimatedValue();
            currentIconTint = AppMotionSpecs.lerpColor(startTint, targetTint, f);
            setColorFilter(currentIconTint);
        });
        animator.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled[0] = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (tintAnimator == animation) {
                    tintAnimator = null;
                }
                if (!cancelled[0]) {
                    currentIconTint = targetTint;
                    setColorFilter(targetTint);
                }
            }
        });
        tintAnimator = animator;
        animator.start();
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
