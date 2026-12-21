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

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.voice.VoiceDuplex;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.design.AppHeaderButton;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.AppMotionSpecs;
import com.ggec.iot.ui.design.motion.LayoutBoundsChoreographer;

/**
 * 通话页悬浮磨砂顶栏：玻璃态圆形按钮 + 中央状态胶囊（状态灯、阶段、时长、双工切换）。
 */
public final class AiCallHeaderView extends RelativeLayout {

    public interface Listener {
        void onClose();
        void onMore(@NonNull View anchor);
        void onToggleDuplex();
    }

    private static final float STATUS_DOT_SIZE = 7f;
    private static final float DUPLEX_ICON_SIZE = 14f;
    private static final float BUTTON_SIZE_DP = 40f;

    private final AiTheme theme;
    private final LinearLayout centerPill;
    private final View statusDot;
    private final GradientDrawable statusDotDrawable;
    private final TextView statusText;
    private final TextView durationText;
    private final LinearLayout duplexButton;
    private final ImageView duplexIcon;
    private final TextView duplexText;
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
    private VoiceDuplex lastDuplex;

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

        AppHeaderButton moreButton = new AppHeaderButton(context, theme.base, AppHeaderButton.Style.GLASS)
                .icon(R.drawable.ic_ai_more)
                .contentDesc(R.string.ai_more_entry)
                .onClick(listener::onMore);
        moreButton.setId(View.generateViewId());
        LayoutParams moreParams = new LayoutParams(btnSize, btnSize);
        moreParams.addRule(ALIGN_PARENT_END);
        moreParams.addRule(CENTER_VERTICAL);
        addView(moreButton, moreParams);

        centerPill = new LinearLayout(context);
        centerPill.setId(View.generateViewId());
        centerPill.setOrientation(LinearLayout.HORIZONTAL);
        centerPill.setGravity(Gravity.CENTER_VERTICAL);
        centerPill.setBackground(theme.glassSurface(BUTTON_SIZE_DP / 2f));
        centerPill.setPadding(theme.dp(14f), 0, theme.dp(10f), 0);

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
        statusParams.leftMargin = theme.dp(7f);
        statusParams.rightMargin = theme.dp(4f);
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
        durParams.leftMargin = theme.dp(4f);
        centerPill.addView(durationText, durParams);

        View divider = new View(context);
        divider.setBackgroundColor(theme.glassStroke);
        LinearLayout.LayoutParams divParams = new LinearLayout.LayoutParams(
                Math.max(1, theme.dp(1f)), theme.dp(14f));
        divParams.leftMargin = theme.dp(10f);
        divParams.rightMargin = theme.dp(8f);
        centerPill.addView(divider, divParams);

        duplexButton = new LinearLayout(context);
        duplexButton.setOrientation(LinearLayout.HORIZONTAL);
        duplexButton.setGravity(Gravity.CENTER);
        duplexButton.setClickable(true);
        duplexButton.setFocusable(true);
        duplexButton.setPadding(theme.dp(6f), theme.dp(4f), theme.dp(6f), theme.dp(4f));

        GradientDrawable duplexRippleMask = new GradientDrawable();
        duplexRippleMask.setCornerRadius(theme.dp(12f));
        duplexRippleMask.setColor(AiTheme.MEDIA_WHITE);
        duplexButton.setBackground(new RippleDrawable(
                ColorStateList.valueOf(theme.brandSoft), null, duplexRippleMask));
        AppMotion.attachPressFeedback(duplexButton, AppTokens.PRESS_SCALE_PILL);
        duplexButton.setOnClickListener(v -> listener.onToggleDuplex());

        duplexIcon = new ImageView(context);
        duplexIcon.setImageResource(R.drawable.ic_ai_swap);
        int iconPx = theme.dp(DUPLEX_ICON_SIZE);
        duplexButton.addView(duplexIcon, new LinearLayout.LayoutParams(iconPx, iconPx));

        duplexText = theme.text(AiTheme.TEXT_CAPTION, theme.brand, AiTheme.Weight.MEDIUM);
        duplexText.setSingleLine(true);
        LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        textParams.leftMargin = theme.dp(4f);
        duplexButton.addView(duplexText, textParams);

        centerPill.addView(duplexButton, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LayoutParams centerParams = new LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, btnSize);
        centerParams.addRule(CENTER_IN_PARENT);
        addView(centerPill, centerParams);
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
            case LISTENING -> theme.callPalette(AiTheme.CallPhase.LISTENING).colorC();
            case SPEAKING, CONNECTING -> theme.brand;
            case THINKING -> theme.callPalette(AiTheme.CallPhase.THINKING).colorB();
            case IDLE, OFFLINE, PERMISSION_DENIED -> theme.text3;
        };
        if (dotColor != lastDotColor) {
            lastDotColor = dotColor;
            animateDotColor(dotColor, animate);
        }
        boolean pulseActive = state.live() || state.phase() == AiCallUiState.Phase.CONNECTING;
        if (pulseActive != lastPulseActive) {
            lastPulseActive = pulseActive;
            updateDotPulse(pulseActive);
        }

        VoiceDuplex currentDuplex = state.duplex();
        if (currentDuplex != lastDuplex) {
            boolean wasSet = lastDuplex != null;
            lastDuplex = currentDuplex;
            boolean isFull = currentDuplex == VoiceDuplex.FULL_DUPLEX;
            int targetColor = isFull ? theme.brand : theme.text2;
            duplexText.setText(isFull ? R.string.ai_call_duplex_full : R.string.ai_call_duplex_half);
            AppMotion.animateTextColor(duplexText, targetColor,
                    (wasSet && animate) ? AppTokens.DURATION_EDGE : 0L);
            duplexIcon.setColorFilter(targetColor);
            if (wasSet && animate) {
                duplexIcon.animate().cancel();
                duplexIcon.animate()
                        .rotationBy(180f)
                        .setDuration(AppTokens.DURATION_NORMAL)
                        .setInterpolator(AppMotionSpecs.Curves.EMPHASIZED_DECELERATE)
                        .start();
            }
            duplexButton.setContentDescription(getContext().getString(
                    R.string.ai_call_duplex_toggle_desc,
                    getContext().getString(isFull ? R.string.ai_call_duplex_full : R.string.ai_call_duplex_half)));
        }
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
