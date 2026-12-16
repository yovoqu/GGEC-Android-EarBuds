package com.ggec.iot.ui.ai.call;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.MotionEvent;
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
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.design.AppTokens;

/**
 * 通话页底部悬浮磨砂胶囊控制舱：
 * 告别厚重全宽白底条，采用悬浮黑曜石玻璃胶囊 + 触感缩放主操作球，与深空流体光场浑然一体。
 */
public final class AiCallControlsView extends LinearLayout {

    public interface Listener {
        void onMicMenuRequested(@NonNull View anchor);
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
    private final GradientDrawable micBg;
    private final GradientDrawable speakerBg;
    private final GradientDrawable heroBg;
    private final Listener listener;
    private boolean currentLive;

    @Nullable
    private AiCallUiState.MicMode renderedMicMode;
    @Nullable
    private AiCallUiState.OutputMode renderedOutputMode;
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

        micBg = new GradientDrawable();
        micBg.setShape(GradientDrawable.OVAL);
        micButton = createCircleButton(SIDE_BUTTON_SIZE, 13f);
        micButton.setBackground(new RippleDrawable(ColorStateList.valueOf(theme.brandSoft), micBg, null));
        FrameLayout micSlot = createControlSlot(micButton, v -> listener.onMicMenuRequested(micButton));

        heroBg = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{CALL_GREEN, CALL_GREEN_END});
        heroBg.setShape(GradientDrawable.OVAL);
        hangUpButton = createHeroButton(HERO_BUTTON_SIZE, 16f);
        FrameLayout hangUpSlot = createControlSlot(hangUpButton, v -> onHeroButtonClicked());

        speakerBg = new GradientDrawable();
        speakerBg.setShape(GradientDrawable.OVAL);
        speakerButton = createCircleButton(SIDE_BUTTON_SIZE, 13f);
        speakerButton.setBackground(new RippleDrawable(ColorStateList.valueOf(theme.brandSoft), speakerBg, null));
        FrameLayout speakerSlot = createControlSlot(speakerButton, v -> listener.onSpeakerMenuRequested(speakerButton));

        addDockItem(buttonsRow, micSlot);
        addDockItem(buttonsRow, hangUpSlot);
        addDockItem(buttonsRow, speakerSlot);

        addView(buttonsRow, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        applyMicLook(AiCallUiState.MicMode.PHONE_MIC);
        applySpeakerLook(AiCallUiState.OutputMode.SPEAKER);
        applyHeroLook(false);
    }

    public void render(@NonNull AiCallUiState state) {
        AiCallUiState.MicMode micMode = state.micMode();
        if (renderedMicMode != micMode) {
            applyMicLook(micMode);
        }
        AiCallUiState.OutputMode outputMode = state.outputMode();
        if (renderedOutputMode != outputMode) {
            applySpeakerLook(outputMode);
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

    /** 兼容保留：悬浮胶囊的外边距已由 AiCallScreen 通过 WindowInsets 注入。 */
    public void setBottomInset(int navBottomPx) {
        // 悬浮胶囊由父容器的 bottomMargin 避让手势条，内部 padding 保持对称。
    }

    private void applyMicLook(@NonNull AiCallUiState.MicMode mode) {
        renderedMicMode = mode;
        switch (mode) {
            case MUTED -> {
                micBg.setColor(theme.warningSoft);
                micBg.setStroke(Math.max(1, theme.dp(1.2f)), theme.warning);
                micButton.setImageResource(R.drawable.ic_ai_call_mic_off);
                micButton.setColorFilter(theme.warning);
                micButton.setContentDescription(getContext().getString(R.string.ai_call_mic_muted_label));
            }
            case BLUETOOTH_MIC -> {
                micBg.setColor(theme.brandSoft);
                micBg.setStroke(Math.max(1, theme.dp(1.2f)), theme.brand);
                micButton.setImageResource(R.drawable.ic_ai_call_bluetooth);
                micButton.setColorFilter(theme.brand);
                micButton.setContentDescription(getContext().getString(R.string.ai_call_mic_bluetooth));
            }
            case PHONE_MIC -> {
                micBg.setColor(theme.fill);
                micBg.setStroke(Math.max(1, theme.dp(1f)), theme.glassStroke);
                micButton.setImageResource(R.drawable.ic_ai_call_mic);
                micButton.setColorFilter(theme.text1);
                micButton.setContentDescription(getContext().getString(R.string.ai_call_mic_label));
            }
        }
    }

    private void applySpeakerLook(@NonNull AiCallUiState.OutputMode mode) {
        renderedOutputMode = mode;
        switch (mode) {
            case MUTED -> {
                speakerBg.setColor(theme.warningSoft);
                speakerBg.setStroke(Math.max(1, theme.dp(1.2f)), theme.warning);
                speakerButton.setImageResource(R.drawable.ic_ai_call_speaker_off);
                speakerButton.setColorFilter(theme.warning);
                speakerButton.setContentDescription(getContext().getString(R.string.ai_call_output_muted_label));
            }
            case BLUETOOTH -> {
                speakerBg.setColor(theme.brandSoft);
                speakerBg.setStroke(Math.max(1, theme.dp(1.2f)), theme.brand);
                speakerButton.setImageResource(R.drawable.ic_ai_call_bluetooth);
                speakerButton.setColorFilter(theme.brand);
                speakerButton.setContentDescription(getContext().getString(R.string.ai_call_output_bluetooth));
            }
            case SPEAKER -> {
                speakerBg.setColor(theme.brandSoft);
                speakerBg.setStroke(Math.max(1, theme.dp(1.2f)), theme.brand);
                speakerButton.setImageResource(R.drawable.ic_ai_call_speaker);
                speakerButton.setColorFilter(theme.brand);
                speakerButton.setContentDescription(getContext().getString(R.string.ai_call_speaker_label));
            }
            case EARPIECE -> {
                speakerBg.setColor(theme.fill);
                speakerBg.setStroke(Math.max(1, theme.dp(1f)), theme.glassStroke);
                speakerButton.setImageResource(R.drawable.ic_ai_call_earpiece);
                speakerButton.setColorFilter(theme.text1);
                speakerButton.setContentDescription(getContext().getString(R.string.ai_call_earpiece_label));
            }
        }
    }

    private void applyHeroLook(boolean live) {
        renderedLive = live;
        currentLive = live;
        if (live) {
            heroBg.setColors(new int[]{HANGUP_RED, HANGUP_RED_END});
            hangUpButton.setImageResource(R.drawable.ic_ai_call_hangup);
            hangUpButton.setContentDescription(getContext().getString(R.string.ai_call_hang_up));
            hangUpButton.setOutlineSpotShadowColor(ColorUtils.setAlphaComponent(HANGUP_RED, 0x80));
        } else {
            heroBg.setColors(new int[]{CALL_GREEN, CALL_GREEN_END});
            hangUpButton.setImageResource(R.drawable.ic_ai_call_start);
            hangUpButton.setContentDescription(getContext().getString(R.string.ai_call_start));
            hangUpButton.setOutlineSpotShadowColor(ColorUtils.setAlphaComponent(CALL_GREEN, 0x80));
        }
    }

    private FrameLayout createControlSlot(View button, OnClickListener onClick) {
        FrameLayout buttonSlot = new FrameLayout(getContext());
        buttonSlot.setClipChildren(false);
        buttonSlot.setClipToPadding(false);
        FrameLayout.LayoutParams slotButtonLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        buttonSlot.addView(button, slotButtonLp);
        buttonSlot.setOnClickListener(onClick);
        buttonSlot.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN -> button.animate().scaleX(0.92f).scaleY(0.92f)
                        .setDuration(AppTokens.DURATION_XS).start();
                case MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                        button.animate().scaleX(1f).scaleY(1f).setDuration(AppTokens.DURATION_FAST).start();
                default -> {
                }
            }
            return false;
        });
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
