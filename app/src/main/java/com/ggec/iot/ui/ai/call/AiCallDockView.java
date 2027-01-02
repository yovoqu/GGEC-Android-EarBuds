package com.ggec.iot.ui.ai.call;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.PorterDuff;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;
import android.widget.LinearLayout;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.widget.AppCompatImageView;
import androidx.core.graphics.ColorUtils;

import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.SurfaceEdgeAnimator;
import com.ggec.iot.ui.design.motion.SurfaceEdgeSpec;

import java.util.Objects;

/**
 * 通话页底部紧凑悬浮玻璃操作舱（取代原 90dp 高宽幅低效底栏）：
 *
 * <p>采用「高密度单手拇指胶囊」架构：总高仅 {@code 60dp}、内容自适应居中悬浮，
 * 聚合 4 枚 48dp 圆形功能键（输入源/静音、音频输出、实时字幕、交流策略）+ 发丝分隔线 +
 * 1 枚 60×48dp 胶囊主操作键（挂断/接通），空间利用率较旧架构翻倍并释放超 40dp 纵向舞台。</p>
 */
public final class AiCallDockView extends LinearLayout {

    public interface Listener {
        void onMicButtonClicked(@NonNull View anchor);
        void onOutputButtonClicked(@NonNull View anchor);
        void onToggleSubtitles();
        void onToggleTurnPolicy();
        void onStartCall();
        void onHangUp();
    }

    private static final float UTILITY_SIZE_DP = 48f;
    private static final float UTILITY_ICON_PAD_DP = 13f;
    private static final float PRIMARY_WIDTH_DP = 60f;
    private static final float PRIMARY_HEIGHT_DP = 48f;
    private static final float PRIMARY_RADIUS_DP = 24f;
    private static final float PRIMARY_ICON_PAD_DP = 12f;
    private static final float DOCK_PAD_H_DP = 7f;
    private static final float DOCK_PAD_V_DP = 6f;
    private static final float DOCK_RADIUS_DP = 30f;
    private static final float ITEM_GAP_DP = 6f;
    private static final float DIVIDER_HEIGHT_DP = 22f;

    @ColorInt private static final int HANGUP_START = AiTheme.HANGUP_START;
    @ColorInt private static final int HANGUP_END = AiTheme.HANGUP_END;
    @ColorInt private static final int CALL_START = AiTheme.CALL_START;
    @ColorInt private static final int CALL_END = AiTheme.CALL_END;

    private final AiTheme theme;
    private final Listener listener;
    private final DockSlotButton micButton;
    private final DockSlotButton outputButton;
    private final DockSlotButton captionsButton;
    private final DockSlotButton turnPolicyButton;
    private final AppCompatImageView primaryButton;
    private final GradientDrawable primaryBg;

    @Nullable
    private AiCallDockState renderedState;
    private boolean currentLive;

    public AiCallDockView(@NonNull Context context, @NonNull AiTheme theme, @NonNull Listener listener) {
        super(context);
        this.theme = Objects.requireNonNull(theme, "theme");
        this.listener = Objects.requireNonNull(listener, "listener");

        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setClipChildren(false);
        setClipToPadding(false);

        int padH = theme.dp(DOCK_PAD_H_DP);
        int padV = theme.dp(DOCK_PAD_V_DP);
        setPadding(padH, padV, padH, padV);

        int radiusPx = theme.dp(DOCK_RADIUS_DP);
        GradientDrawable dockSurface = theme.roundedStroke(
                ColorUtils.setAlphaComponent(theme.cardElevated, 0xDB),
                DOCK_RADIUS_DP,
                theme.glassStroke,
                1f);
        setBackground(dockSurface);
        setElevation(theme.dp(10f));
        setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radiusPx);
                outline.setAlpha(1f);
            }
        });
        setClipToOutline(false);
        setOutlineSpotShadowColor(ColorUtils.setAlphaComponent(AiTheme.MEDIA_BLACK, 0x7A));
        setOutlineAmbientShadowColor(ColorUtils.setAlphaComponent(AiTheme.MEDIA_BLACK, 0x44));

        int gapPx = theme.dp(ITEM_GAP_DP);
        int utilitySizePx = theme.dp(UTILITY_SIZE_DP);

        micButton = new DockSlotButton(context, theme);
        micButton.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            this.listener.onMicButtonClicked(micButton);
        });
        addView(micButton, new LayoutParams(utilitySizePx, utilitySizePx));

        outputButton = new DockSlotButton(context, theme);
        outputButton.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            this.listener.onOutputButtonClicked(outputButton);
        });
        addView(outputButton, utilityParams(utilitySizePx, gapPx));

        captionsButton = new DockSlotButton(context, theme);
        captionsButton.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            this.listener.onToggleSubtitles();
        });
        addView(captionsButton, utilityParams(utilitySizePx, gapPx));

        turnPolicyButton = new DockSlotButton(context, theme);
        turnPolicyButton.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            this.listener.onToggleTurnPolicy();
        });
        addView(turnPolicyButton, utilityParams(utilitySizePx, gapPx));

        // 柔和垂直发丝线：清晰区隔高频辅助控制与核心会话通断操作
        View divider = new View(context);
        divider.setBackgroundColor(ColorUtils.setAlphaComponent(theme.text1, 0x1F));
        LayoutParams dividerLp = new LayoutParams(Math.max(1, theme.dp(1f)), theme.dp(DIVIDER_HEIGHT_DP));
        dividerLp.setMarginStart(gapPx);
        dividerLp.setMarginEnd(gapPx);
        addView(divider, dividerLp);

        primaryBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{CALL_START, CALL_END});
        primaryBg.setCornerRadius(theme.dpf(PRIMARY_RADIUS_DP));

        primaryButton = createPrimaryButton(context);
        primaryButton.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            if (currentLive) {
                this.listener.onHangUp();
            } else {
                this.listener.onStartCall();
            }
        });
        addView(primaryButton, new LayoutParams(theme.dp(PRIMARY_WIDTH_DP), theme.dp(PRIMARY_HEIGHT_DP)));

        render(AiCallDockState.from(AiCallUiState.idle()));
    }

    public void render(@NonNull AiCallUiState state) {
        render(AiCallDockState.from(state));
    }

    public void render(@NonNull AiCallDockState next) {
        AiCallDockState prev = renderedState;
        if (Objects.equals(prev, next)) {
            return;
        }
        boolean animate = prev != null && isAttachedToWindow() && isLaidOut();
        renderedState = next;

        if (prev == null || !prev.mic().equals(next.mic())) {
            micButton.render(next.mic(), animate);
        }
        if (prev == null || !prev.output().equals(next.output())) {
            outputButton.render(next.output(), animate);
        }
        if (prev == null || !prev.captions().equals(next.captions())) {
            captionsButton.render(next.captions(), animate);
        }
        if (prev == null || !prev.turnPolicy().equals(next.turnPolicy())) {
            turnPolicyButton.render(next.turnPolicy(), animate);
        }
        if (prev == null || !prev.primaryAction().equals(next.primaryAction())) {
            applyPrimaryAction(next.primaryAction(), animate);
        }
    }

    private void applyPrimaryAction(@NonNull AiCallDockState.PrimaryActionSpec action, boolean animate) {
        boolean live = action.live();
        currentLive = live;
        if (live) {
            SurfaceEdgeAnimator.animateGradientColors(
                    primaryButton, primaryBg,
                    CALL_START, HANGUP_START, CALL_END, HANGUP_END,
                    animate ? AppTokens.DURATION_NORMAL : 0L);
            primaryButton.setOutlineSpotShadowColor(ColorUtils.setAlphaComponent(HANGUP_START, 0x8A));
        } else {
            SurfaceEdgeAnimator.animateGradientColors(
                    primaryButton, primaryBg,
                    HANGUP_START, CALL_START, HANGUP_END, CALL_END,
                    animate ? AppTokens.DURATION_NORMAL : 0L);
            primaryButton.setOutlineSpotShadowColor(ColorUtils.setAlphaComponent(CALL_START, 0x8A));
        }
        primaryButton.setImageResource(action.iconRes());
        primaryButton.setContentDescription(getContext().getString(action.contentDescRes()));
        if (animate) {
            AppMotion.pulseScale(primaryButton, 0.88f, AppTokens.DURATION_NORMAL);
        }
    }

    @NonNull
    private AppCompatImageView createPrimaryButton(@NonNull Context context) {
        AppCompatImageView button = new AppCompatImageView(context);
        int padPx = theme.dp(PRIMARY_ICON_PAD_DP);
        button.setPadding(padPx, padPx, padPx, padPx);
        button.setScaleType(ImageView.ScaleType.FIT_CENTER);
        button.setColorFilter(Color.WHITE, PorterDuff.Mode.SRC_IN);
        button.setElevation(theme.dp(6f));
        GradientDrawable mask = theme.rounded(AiTheme.MEDIA_WHITE, PRIMARY_RADIUS_DP);
        button.setBackground(new RippleDrawable(
                ColorStateList.valueOf(theme.base.rippleOnAccent), primaryBg, mask));
        button.setClickable(true);
        button.setFocusable(true);
        AppMotion.attachPressFeedback(button, AppTokens.PRESS_SCALE_BUTTON);
        return button;
    }

    @NonNull
    private static LayoutParams utilityParams(int sizePx, int marginStartPx) {
        LayoutParams lp = new LayoutParams(sizePx, sizePx);
        lp.setMarginStart(marginStartPx);
        return lp;
    }

    /** 统一圆形功能槽位按钮：负责平滑表面描边变形、语义着色与微弹性按压反馈。 */
    private static final class DockSlotButton extends AppCompatImageView {

        private final AiTheme theme;
        private int lastIconRes;

        DockSlotButton(@NonNull Context context, @NonNull AiTheme theme) {
            super(context);
            this.theme = theme;
            int padPx = theme.dp(UTILITY_ICON_PAD_DP);
            setPadding(padPx, padPx, padPx, padPx);
            setScaleType(ImageView.ScaleType.FIT_CENTER);
            setClickable(true);
            setFocusable(true);

            GradientDrawable bg = new GradientDrawable();
            bg.setShape(GradientDrawable.OVAL);
            GradientDrawable mask = theme.circle(AiTheme.MEDIA_WHITE);
            setBackground(new RippleDrawable(
                    ColorStateList.valueOf(theme.brandSoft), bg, mask));
            AppMotion.attachPressFeedback(this, AppTokens.PRESS_SCALE_BUTTON);
        }

        void render(@NonNull AiCallDockState.SlotSpec spec, boolean animate) {
            boolean iconChanged = lastIconRes != 0 && lastIconRes != spec.iconRes();
            lastIconRes = spec.iconRes();
            setImageResource(spec.iconRes());

            int fill;
            int stroke;
            float strokeDp;
            int iconTint;
            switch (spec.tone()) {
                case ACTIVE -> {
                    fill = theme.brandSoft;
                    stroke = theme.brandBorder;
                    strokeDp = 1.15f;
                    iconTint = theme.brand;
                }
                case WARNING -> {
                    fill = theme.warningSoft;
                    stroke = theme.warning;
                    strokeDp = 1.15f;
                    iconTint = theme.warning;
                }
                case NEUTRAL -> {
                    fill = ColorUtils.setAlphaComponent(AiTheme.MEDIA_WHITE, 0x10);
                    stroke = ColorUtils.setAlphaComponent(AiTheme.MEDIA_WHITE, 0x18);
                    strokeDp = 0.9f;
                    iconTint = theme.text1;
                }
                default -> throw new IllegalStateException("Unexpected tone: " + spec.tone());
            }

            setColorFilter(iconTint, PorterDuff.Mode.SRC_IN);
            SurfaceEdgeAnimator.apply(
                    this,
                    SurfaceEdgeSpec.oval(fill, stroke, Math.max(1f, theme.dpf(strokeDp)), 0f),
                    animate);

            if (iconChanged && animate) {
                AppMotion.pulseScale(this, 0.90f, AppTokens.DURATION_FAST);
            }

            if (spec.contentDescArgRes() != 0) {
                setContentDescription(getContext().getString(
                        spec.contentDescRes(),
                        getContext().getString(spec.contentDescArgRes())));
            } else {
                setContentDescription(getContext().getString(spec.contentDescRes()));
            }
        }
    }
}
