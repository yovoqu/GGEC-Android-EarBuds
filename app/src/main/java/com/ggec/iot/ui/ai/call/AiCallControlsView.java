package com.ggec.iot.ui.ai.call;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.model.AiAudioInputSource;
import com.ggec.iot.domain.ai.port.AiAudioRoute;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.SurfaceEdgeAnimator;
import com.ggec.iot.ui.design.motion.SurfaceEdgeSpec;

/**
 * 通话页底部悬浮磨砂胶囊控制舱：
 * 左键为纯本机麦克风静音开关，中键为开始/挂断主操作球，右键为双向音频路由选择菜单。
 */
public final class AiCallControlsView extends LinearLayout {

    public interface Listener {
        void onMicButtonClicked(@NonNull View anchor);
        void onSpeakerMenuRequested(@NonNull View anchor);
        void onStartCall();
        void onHangUp();
    }

    private static final float SIDE_BUTTON_SIZE = 54f;
    private static final float HERO_BUTTON_SIZE = 66f;
    private static final float DOCK_RADIUS_DP = 44f;
    @ColorInt private static final int HANGUP_RED = AiTheme.HANGUP_START;
    @ColorInt private static final int HANGUP_RED_END = AiTheme.HANGUP_END;
    @ColorInt private static final int CALL_GREEN = AiTheme.CALL_START;
    @ColorInt private static final int CALL_GREEN_END = AiTheme.CALL_END;

    private final AiTheme theme;
    private final ImageView micButton;
    private final ImageView hangUpButton;
    private final ImageView speakerButton;
    private final GradientDrawable heroBg;
    private final Listener listener;
    private boolean currentLive;

    @Nullable
    private AiAudioInputSource renderedInputSource;
    @Nullable
    private AiAudioRoute renderedRoute;
    @Nullable
    private Boolean renderedLive;

    public AiCallControlsView(@NonNull Context context, @NonNull AiTheme theme, @NonNull Listener listener) {
        super(context);
        this.theme = theme;
        this.listener = listener;

        setOrientation(VERTICAL);
        setGravity(Gravity.CENTER_HORIZONTAL);
        setClipChildren(false);
        setClipToPadding(false);

        int padH = theme.dp(18f);
        int padV = theme.dp(12f);
        setPadding(padH, padV, padH, padV);

        int radiusPx = theme.dp(DOCK_RADIUS_DP);
        GradientDrawable dockBg = theme.roundedStroke(
                ColorUtils.setAlphaComponent(theme.cardElevated, 0xCC),
                DOCK_RADIUS_DP,
                theme.glassStroke,
                1f);
        setBackground(dockBg);
        setElevation(theme.dp(12f));
        setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radiusPx);
                outline.setAlpha(1.0f);
            }
        });
        setClipToOutline(false);
        setOutlineSpotShadowColor(ColorUtils.setAlphaComponent(AiTheme.MEDIA_BLACK, 0x70));
        setOutlineAmbientShadowColor(ColorUtils.setAlphaComponent(AiTheme.MEDIA_BLACK, 0x40));

        LinearLayout buttonsRow = new LinearLayout(context);
        buttonsRow.setOrientation(HORIZONTAL);
        buttonsRow.setGravity(Gravity.CENTER_VERTICAL);
        buttonsRow.setClipChildren(false);
        buttonsRow.setClipToPadding(false);

        GradientDrawable micBg = new GradientDrawable();
        micBg.setShape(GradientDrawable.OVAL);
        micButton = createCircleButton(SIDE_BUTTON_SIZE, 13f);
        micButton.setBackground(new RippleDrawable(ColorStateList.valueOf(theme.brandSoft), micBg, null));
        FrameLayout micSlot = createControlSlot(micButton, v -> listener.onMicButtonClicked(micButton));

        heroBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{CALL_GREEN, CALL_GREEN_END});
        heroBg.setShape(GradientDrawable.OVAL);
        hangUpButton = createHeroButton(HERO_BUTTON_SIZE, 16f);
        FrameLayout hangUpSlot = createControlSlot(hangUpButton, v -> onHeroButtonClicked());

        GradientDrawable speakerBg = new GradientDrawable();
        speakerBg.setShape(GradientDrawable.OVAL);
        speakerButton = createCircleButton(SIDE_BUTTON_SIZE, 13f);
        speakerButton.setBackground(new RippleDrawable(ColorStateList.valueOf(theme.brandSoft), speakerBg, null));
        FrameLayout speakerSlot = createControlSlot(speakerButton, v -> listener.onSpeakerMenuRequested(speakerButton));

        addDockItem(buttonsRow, micSlot);
        addDockItem(buttonsRow, hangUpSlot);
        addDockItem(buttonsRow, speakerSlot);

        addView(buttonsRow, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        applyMicLook(AiAudioInputSource.PHONE_MIC);
        applySpeakerLook(AiAudioRoute.SPEAKER);
        applyHeroLook(false);
    }

    public void render(@NonNull AiCallUiState state) {
        AiAudioInputSource inputSource = state.micMuted()
                ? AiAudioInputSource.MUTED
                : state.inputSource();
        if (renderedInputSource != inputSource) {
            applyMicLook(inputSource);
        }
        AiAudioRoute route = state.route();
        if (renderedRoute != route) {
            applySpeakerLook(route);
        }
        boolean live = state.live();
        if (renderedLive == null || renderedLive != live) {
            applyHeroLook(live);
        }
    }

    private void onHeroButtonClicked() {
        if (currentLive) {
            listener.onHangUp();
        } else {
            listener.onStartCall();
        }
    }

    private void applyMicLook(@NonNull AiAudioInputSource source) {
        boolean animate = renderedInputSource != null && isAttachedToWindow() && isLaidOut();
        renderedInputSource = source;
        int fill;
        int stroke;
        float strokeDp;
        switch (source) {
            case MUTED -> {
                fill = theme.warningSoft;
                stroke = theme.warning;
                strokeDp = 1.2f;
                micButton.setImageResource(R.drawable.ic_ai_call_mic_off);
                micButton.setColorFilter(theme.warning);
                micButton.setContentDescription(getContext().getString(R.string.ai_call_unmute));
            }
            case BLUETOOTH_DEVICE -> {
                fill = theme.brandSoft;
                stroke = theme.brand;
                strokeDp = 1.2f;
                micButton.setImageResource(R.drawable.ic_ai_call_bluetooth);
                micButton.setColorFilter(theme.brand);
                micButton.setContentDescription(getContext().getString(R.string.ai_call_input_bluetooth));
            }
            case PHONE_MIC -> {
                fill = theme.fill;
                stroke = theme.glassStroke;
                strokeDp = 1f;
                micButton.setImageResource(R.drawable.ic_ai_call_mic);
                micButton.setColorFilter(theme.text1);
                micButton.setContentDescription(getContext().getString(R.string.ai_call_input_phone_mic));
            }
            default -> {
                fill = theme.fill;
                stroke = theme.glassStroke;
                strokeDp = 1f;
            }
        }
        SurfaceEdgeAnimator.apply(micButton,
                SurfaceEdgeSpec.oval(fill, stroke, Math.max(1f, theme.base.dpf(strokeDp)), 0f),
                animate);
    }

    private void applySpeakerLook(@NonNull AiAudioRoute route) {
        boolean animate = renderedRoute != null && isAttachedToWindow() && isLaidOut();
        renderedRoute = route;
        int fill;
        int stroke;
        float strokeDp;
        switch (route) {
            case MUTED -> {
                fill = theme.warningSoft;
                stroke = theme.warning;
                strokeDp = 1.2f;
                speakerButton.setImageResource(R.drawable.ic_ai_call_speaker_off);
                speakerButton.setColorFilter(theme.warning);
                speakerButton.setContentDescription(getContext().getString(R.string.ai_call_output_muted_label));
            }
            case BLUETOOTH -> {
                fill = theme.brandSoft;
                stroke = theme.brand;
                strokeDp = 1.2f;
                speakerButton.setImageResource(R.drawable.ic_ai_call_bluetooth);
                speakerButton.setColorFilter(theme.brand);
                speakerButton.setContentDescription(getContext().getString(R.string.ai_call_output_bluetooth));
            }
            case SPEAKER -> {
                fill = theme.brandSoft;
                stroke = theme.brand;
                strokeDp = 1.2f;
                speakerButton.setImageResource(R.drawable.ic_ai_call_speaker);
                speakerButton.setColorFilter(theme.brand);
                speakerButton.setContentDescription(getContext().getString(R.string.ai_call_speaker_label));
            }
            case EARPIECE -> {
                fill = theme.fill;
                stroke = theme.glassStroke;
                strokeDp = 1f;
                speakerButton.setImageResource(R.drawable.ic_ai_call_earpiece);
                speakerButton.setColorFilter(theme.text1);
                speakerButton.setContentDescription(getContext().getString(R.string.ai_call_earpiece_label));
            }
            default -> {
                fill = theme.fill;
                stroke = theme.glassStroke;
                strokeDp = 1f;
            }
        }
        SurfaceEdgeAnimator.apply(speakerButton,
                SurfaceEdgeSpec.oval(fill, stroke, Math.max(1f, theme.base.dpf(strokeDp)), 0f),
                animate);
    }

    private void applyHeroLook(boolean live) {
        boolean animate = renderedLive != null && isAttachedToWindow() && isLaidOut();
        renderedLive = live;
        currentLive = live;
        if (live) {
            SurfaceEdgeAnimator.animateGradientColors(
                    hangUpButton, heroBg, CALL_GREEN, HANGUP_RED, CALL_GREEN_END, HANGUP_RED_END,
                    animate ? AppTokens.DURATION_NORMAL : 0L);
            hangUpButton.setImageResource(R.drawable.ic_ai_call_hangup);
            hangUpButton.setContentDescription(getContext().getString(R.string.ai_call_hang_up));
            hangUpButton.setOutlineSpotShadowColor(ColorUtils.setAlphaComponent(HANGUP_RED, 0x80));
        } else {
            SurfaceEdgeAnimator.animateGradientColors(
                    hangUpButton, heroBg, HANGUP_RED, CALL_GREEN, HANGUP_RED_END, CALL_GREEN_END,
                    animate ? AppTokens.DURATION_NORMAL : 0L);
            hangUpButton.setImageResource(R.drawable.ic_ai_call_start);
            hangUpButton.setContentDescription(getContext().getString(R.string.ai_call_start));
            hangUpButton.setOutlineSpotShadowColor(ColorUtils.setAlphaComponent(CALL_GREEN, 0x80));
        }
        if (animate) {
            AppMotion.pulseScale(hangUpButton, 0.88f, AppTokens.DURATION_NORMAL);
        }
    }

    private FrameLayout createControlSlot(View button, OnClickListener onClick) {
        FrameLayout buttonSlot = new FrameLayout(getContext());
        buttonSlot.setClipChildren(false);
        buttonSlot.setClipToPadding(false);
        FrameLayout.LayoutParams slotButtonLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        buttonSlot.addView(button, slotButtonLp);
        buttonSlot.setClickable(true);
        buttonSlot.setFocusable(true);
        buttonSlot.setOnClickListener(onClick);
        AppMotion.attachPressFeedback(buttonSlot, button, AppTokens.PRESS_SCALE_BUTTON);
        return buttonSlot;
    }

    private void addDockItem(LinearLayout dock, View item) {
        LayoutParams lp = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        dock.addView(item, lp);
    }

    private ImageView createCircleButton(float sizeDp, float paddingDp) {
        ImageView iv = new ImageView(getContext());
        int sizePx = theme.dp(sizeDp);
        int padPx = theme.dp(paddingDp);
        iv.setLayoutParams(new ViewGroup.LayoutParams(sizePx, sizePx));
        iv.setPadding(padPx, padPx, padPx, padPx);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        return iv;
    }

    private ImageView createHeroButton(float sizeDp, float paddingDp) {
        ImageView iv = new ImageView(getContext());
        int sizePx = theme.dp(sizeDp);
        int padPx = theme.dp(paddingDp);
        iv.setLayoutParams(new ViewGroup.LayoutParams(sizePx, sizePx));
        iv.setPadding(padPx, padPx, padPx, padPx);
        iv.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        iv.setImageResource(R.drawable.ic_ai_call_start);
        iv.setColorFilter(Color.WHITE);
        iv.setElevation(theme.dp(8f));
        iv.setBackground(new RippleDrawable(ColorStateList.valueOf(theme.base.rippleOnAccent), heroBg, null));
        return iv;
    }
}
