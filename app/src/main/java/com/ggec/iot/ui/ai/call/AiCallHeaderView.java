package com.ggec.iot.ui.ai.call;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.domain.ai.voice.VoiceTurnPolicy;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.design.AppHeaderButton;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.AppMotionSpecs;
import com.ggec.iot.ui.design.motion.LayoutBoundsChoreographer;

/**
 * 通话页悬浮磨砂顶栏：
 * 左侧返回 + 中央状态胶囊（状态灯、阶段、时长、交流模式切换）+ 右侧双按钮（当前模型图标 + 实时字幕开关）。
 */
public final class AiCallHeaderView extends RelativeLayout {

    public interface Listener {
        void onClose();
        void onModelClick(@NonNull View anchor);
        void onToggleSubtitles();
        void onToggleTurnPolicy();
    }

    private static final float STATUS_DOT_SIZE = 7f;
    private static final float TURN_POLICY_ICON_SIZE = 14f;
    private static final float BUTTON_SIZE_DP = 40f;
    private static final float RIGHT_BUTTON_GAP_DP = 8f;

    private final AiTheme theme;
    private final AppHeaderButton modelButton;
    private final AppHeaderButton subtitleButton;
    private final LinearLayout centerPill;
    private final View statusDot;
    private final GradientDrawable statusDotDrawable;
    private final TextView statusText;
    private final TextView durationText;
    private final LinearLayout turnPolicyButton;
    private final ImageView turnPolicyIcon;
    private final TextView turnPolicyText;
    @Nullable
    private ObjectAnimator dotPulse;
    @Nullable
    private ValueAnimator dotColorAnimator;
    private boolean lastPulseActive;

    private int lastTitle;
    private int lastDurationSeconds = -1;
    private int lastDotColor = Integer.MIN_VALUE;
    private int currentDotColor = Integer.MIN_VALUE;
    @Nullable
    private VoiceTurnPolicy lastTurnPolicy;
    @Nullable
    private AiVoiceModel lastModel;
    @Nullable
    private Boolean lastCaptionsVisible;

    public AiCallHeaderView(@NonNull Context context, @NonNull AiTheme theme, @NonNull Listener listener) {
        super(context);
        this.theme = theme;

        int pad = theme.dp(AiTheme.PAGE_INSET);
        setPadding(pad, theme.dp(AiTheme.SPACE_S), pad, theme.dp(AiTheme.SPACE_S));

        int btnSize = theme.dp(BUTTON_SIZE_DP);

        AppHeaderButton closeButton = new AppHeaderButton(context, theme.base, AppHeaderButton.Style.GLASS)
                .icon(R.drawable.ic_ai_back)
                .contentDesc(R.string.ai_call_close)
                .onClick(v -> listener.onClose());
        closeButton.setId(View.generateViewId());
        LayoutParams closeParams = new LayoutParams(btnSize, btnSize);
        closeParams.addRule(ALIGN_PARENT_START);
        closeParams.addRule(CENTER_VERTICAL);
        addView(closeButton, closeParams);

        // 右侧双按钮：模型图标按钮 + 实时字幕开关按钮
        LinearLayout rightActions = new LinearLayout(context);
        rightActions.setId(View.generateViewId());
        rightActions.setOrientation(LinearLayout.HORIZONTAL);
        rightActions.setGravity(Gravity.CENTER_VERTICAL);

        modelButton = new AppHeaderButton(context, theme.base, AppHeaderButton.Style.GLASS)
                .icon(iconForModel(AiVoiceModel.defaultModel()))
                .contentDesc(R.string.ai_call_model_switch_desc)
                .onClick(listener::onModelClick);
        rightActions.addView(modelButton, new LinearLayout.LayoutParams(btnSize, btnSize));

        subtitleButton = new AppHeaderButton(context, theme.base, AppHeaderButton.Style.TOGGLE)
                .icon(R.drawable.ic_ai_call_subtitles)
                .contentDesc(R.string.ai_call_subtitles_toggle)
                .onClick(v -> listener.onToggleSubtitles());
        LinearLayout.LayoutParams subBtnLp = new LinearLayout.LayoutParams(btnSize, btnSize);
        subBtnLp.setMarginStart(theme.dp(RIGHT_BUTTON_GAP_DP));
        rightActions.addView(subtitleButton, subBtnLp);

        LayoutParams rightParams = new LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rightParams.addRule(ALIGN_PARENT_END);
        rightParams.addRule(CENTER_VERTICAL);
        addView(rightActions, rightParams);

        // 中央状态胶囊：安全约束在左侧返回与右侧双按钮之间，窄屏自动让位不重叠
        LinearLayout centerSlot = new LinearLayout(context);
        centerSlot.setGravity(Gravity.CENTER);
        LayoutParams slotParams = new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, btnSize);
        slotParams.addRule(END_OF, closeButton.getId());
        slotParams.addRule(START_OF, rightActions.getId());
        slotParams.addRule(CENTER_VERTICAL);
        slotParams.setMarginStart(theme.dp(4f));
        slotParams.setMarginEnd(theme.dp(4f));
        addView(centerSlot, slotParams);

        centerPill = new LinearLayout(context);
        centerPill.setId(View.generateViewId());
        centerPill.setOrientation(LinearLayout.HORIZONTAL);
        centerPill.setGravity(Gravity.CENTER_VERTICAL);
        centerPill.setBackground(theme.glassSurface(BUTTON_SIZE_DP / 2f));
        centerPill.setPadding(theme.dp(9f), 0, theme.dp(6f), 0);

        statusDot = new View(context);
        statusDotDrawable = new GradientDrawable();
        statusDotDrawable.setShape(GradientDrawable.OVAL);
        statusDotDrawable.setColor(theme.brand);
        statusDot.setBackground(statusDotDrawable);
        int dotPx = theme.dp(STATUS_DOT_SIZE);
        centerPill.addView(statusDot, new LinearLayout.LayoutParams(dotPx, dotPx));

        statusText = theme.text(AiTheme.TEXT_SUBHEAD, theme.text1, AiTheme.Weight.MEDIUM);
        statusText.setSingleLine(true);
        statusText.setEllipsize(TextUtils.TruncateAt.END);
        statusText.setText(R.string.ai_call_phase_idle);
        LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        statusParams.leftMargin = theme.dp(5f);
        statusParams.rightMargin = theme.dp(2f);
        centerPill.addView(statusText, statusParams);

        TextView dotSeparator = theme.text(AiTheme.TEXT_SUBHEAD, theme.text3);
        dotSeparator.setText("·");
        centerPill.addView(dotSeparator, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        durationText = theme.text(AiTheme.TEXT_SUBHEAD, theme.text2);
        durationText.setSingleLine(true);
        durationText.setFontFeatureSettings("tnum");
        durationText.setText("00:00");
        LinearLayout.LayoutParams durParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        durParams.leftMargin = theme.dp(2f);
        centerPill.addView(durationText, durParams);

        View divider = new View(context);
        divider.setBackgroundColor(theme.glassStroke);
        LinearLayout.LayoutParams divParams = new LinearLayout.LayoutParams(
                Math.max(1, theme.dp(1f)), theme.dp(14f));
        divParams.leftMargin = theme.dp(6f);
        divParams.rightMargin = theme.dp(4f);
        centerPill.addView(divider, divParams);

        turnPolicyButton = new LinearLayout(context);
        turnPolicyButton.setOrientation(LinearLayout.HORIZONTAL);
        turnPolicyButton.setGravity(Gravity.CENTER);
        turnPolicyButton.setClickable(true);
        turnPolicyButton.setFocusable(true);
        turnPolicyButton.setPadding(theme.dp(4f), theme.dp(4f), theme.dp(4f), theme.dp(4f));

        GradientDrawable turnPolicyRippleMask = new GradientDrawable();
        turnPolicyRippleMask.setCornerRadius(theme.dp(12f));
        turnPolicyRippleMask.setColor(AiTheme.MEDIA_WHITE);
        turnPolicyButton.setBackground(new RippleDrawable(
                ColorStateList.valueOf(theme.brandSoft), null, turnPolicyRippleMask));
        AppMotion.attachPressFeedback(turnPolicyButton, AppTokens.PRESS_SCALE_PILL);
        turnPolicyButton.setOnClickListener(v -> listener.onToggleTurnPolicy());

        turnPolicyIcon = new ImageView(context);
        turnPolicyIcon.setImageResource(R.drawable.ic_ai_swap);
        int iconPx = theme.dp(TURN_POLICY_ICON_SIZE);
        turnPolicyButton.addView(turnPolicyIcon, new LinearLayout.LayoutParams(iconPx, iconPx));

        turnPolicyText = theme.text(AiTheme.TEXT_CAPTION, theme.brand, AiTheme.Weight.MEDIUM);
        turnPolicyText.setSingleLine(true);
        LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        textParams.leftMargin = theme.dp(3f);
        turnPolicyButton.addView(turnPolicyText, textParams);

        centerPill.addView(turnPolicyButton, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        centerSlot.addView(centerPill, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, btnSize));
    }

    public void render(@NonNull AiCallUiState state) {
        boolean animate = isAttachedToWindow() && isLaidOut();
        if (state.title() != lastTitle) {
            if (lastTitle != 0 && animate) {
                LayoutBoundsChoreographer.beginBoundsTransition(this, AppTokens.DURATION_EDGE, statusDot);
            }
            lastTitle = state.title();
            statusText.setText(state.title());
        }
        if (state.durationSeconds() != lastDurationSeconds) {
            lastDurationSeconds = state.durationSeconds();
            durationText.setText(state.formattedDuration());
        }

        int dotColor = switch (state.phase()) {
            case CONNECTED_READY -> 0xFF2CE5A7;
            case LISTENING -> theme.callPalette(AiTheme.CallPhase.LISTENING).colorC();
            case SILENT_LISTENING -> state.visualStreamActive() ? 0xFF2EF2CE : 0xFF38B6C8;
            case SPEAKING, CONNECTING -> theme.brand;
            case WAKING -> 0xFF70F3FF;
            case THINKING -> theme.callPalette(AiTheme.CallPhase.THINKING).colorB();
            case RECONNECTING -> theme.warning;
            case ERROR, PERMISSION_DENIED -> theme.alert;
            case STANDBY -> 0xFF3E7B96;
            case IDLE, MUTED, PAUSED, ENDED -> theme.text3;
        };
        if (dotColor != lastDotColor) {
            lastDotColor = dotColor;
            animateDotColor(dotColor, animate);
        }
        boolean pulseActive = state.live()
                && state.phase() != AiCallUiState.Phase.MUTED
                && state.phase() != AiCallUiState.Phase.PAUSED
                && state.phase() != AiCallUiState.Phase.CONNECTED_READY;
        if (pulseActive != lastPulseActive) {
            lastPulseActive = pulseActive;
            updateDotPulse(pulseActive);
        }

        VoiceTurnPolicy currentTurnPolicy = state.turnPolicy();
        if (currentTurnPolicy != lastTurnPolicy) {
            boolean wasSet = lastTurnPolicy != null;
            lastTurnPolicy = currentTurnPolicy;
            boolean isBargeIn = currentTurnPolicy == VoiceTurnPolicy.BARGE_IN;
            int targetColor = isBargeIn ? theme.brand : theme.text2;
            turnPolicyText.setText(isBargeIn
                    ? R.string.ai_call_turn_barge_in
                    : R.string.ai_call_turn_by_turn);
            AppMotion.animateTextColor(turnPolicyText, targetColor,
                    (wasSet && animate) ? AppTokens.DURATION_EDGE : 0L);
            turnPolicyIcon.setColorFilter(targetColor);
            if (wasSet && animate) {
                turnPolicyIcon.animate().cancel();
                turnPolicyIcon.animate()
                        .rotationBy(180f)
                        .setDuration(AppTokens.DURATION_NORMAL)
                        .setInterpolator(AppMotionSpecs.Curves.EMPHASIZED_DECELERATE)
                        .start();
            }
            turnPolicyButton.setContentDescription(getContext().getString(
                    R.string.ai_call_turn_policy_toggle_desc,
                    getContext().getString(isBargeIn
                            ? R.string.ai_call_turn_barge_in
                            : R.string.ai_call_turn_by_turn)));
        }

        AiVoiceModel activeModel = state.activeVoiceModel();
        if (activeModel != lastModel) {
            lastModel = activeModel;
            modelButton.icon(iconForModel(activeModel));
            modelButton.setContentDescription(getContext().getString(
                    R.string.ai_call_model_current_desc, activeModel.displayName()));
        }

        boolean captionsVisible = state.captionsVisible();
        if (lastCaptionsVisible == null || lastCaptionsVisible != captionsVisible) {
            lastCaptionsVisible = captionsVisible;
            subtitleButton.setActive(captionsVisible);
            subtitleButton.setAlpha(captionsVisible ? 1f : 0.72f);
            subtitleButton.setContentDescription(getContext().getString(
                    captionsVisible ? R.string.ai_call_subtitles_on : R.string.ai_call_subtitles_off));
        }
    }

    @DrawableRes
    static int iconForModel(@NonNull AiVoiceModel model) {
        return switch (model) {
            case CHATGPT -> R.drawable.ic_ai_provider_chatgpt;
            case QWEN -> R.drawable.ic_ai_provider_qwen;
        };
    }

    private void animateDotColor(int targetColor, boolean animate) {
        if (dotColorAnimator != null) {
            dotColorAnimator.cancel();
            dotColorAnimator = null;
        }
        if (!animate || currentDotColor == Integer.MIN_VALUE) {
            currentDotColor = targetColor;
            statusDotDrawable.setColor(targetColor);
            return;
        }
        int startColor = currentDotColor;
        ValueAnimator anim = ValueAnimator.ofFloat(0f, 1f);
        anim.setDuration(AppTokens.DURATION_NORMAL);
        anim.setInterpolator(AppMotionSpecs.Curves.STANDARD);
        final boolean[] cancelled = {false};
        anim.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            currentDotColor = AppMotionSpecs.lerpColor(startColor, targetColor, f);
            statusDotDrawable.setColor(currentDotColor);
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled[0] = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (dotColorAnimator == animation) {
                    dotColorAnimator = null;
                }
                if (!cancelled[0]) {
                    currentDotColor = targetColor;
                    statusDotDrawable.setColor(targetColor);
                }
            }
        });
        dotColorAnimator = anim;
        anim.start();
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (lastPulseActive) {
            updateDotPulse(true);
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        updateDotPulse(false);
        if (dotColorAnimator != null) {
            dotColorAnimator.cancel();
            dotColorAnimator = null;
        }
        super.onDetachedFromWindow();
    }

    private void updateDotPulse(boolean active) {
        if (dotPulse != null) {
            dotPulse.cancel();
            dotPulse = null;
        }
        if (!active) {
            statusDot.setAlpha(1f);
            return;
        }
        dotPulse = ObjectAnimator.ofFloat(statusDot, View.ALPHA, 1f, 0.35f);
        dotPulse.setDuration(900L);
        dotPulse.setRepeatCount(ValueAnimator.INFINITE);
        dotPulse.setRepeatMode(ValueAnimator.REVERSE);
        dotPulse.start();
    }
}
