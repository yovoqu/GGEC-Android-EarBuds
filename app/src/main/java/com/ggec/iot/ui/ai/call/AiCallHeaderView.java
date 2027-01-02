package com.ggec.iot.ui.ai.call;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.RelativeLayout;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.R;
import com.ggec.iot.domain.ai.model.AiVoiceModel;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.design.AppHeaderButton;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotionSpecs;
import com.ggec.iot.ui.design.motion.LayoutBoundsChoreographer;

/**
 * 通话页极简对称悬浮顶栏：
 * 左侧返回（40dp）+ 中央纯净状态胶囊（状态灯 · 阶段 · 通话时长）+ 右侧语音模型切换（40dp）。
 *
 * <p>字幕开关与交流策略已下沉至底部单手紧凑操作舱，使顶部视觉严格对称且状态文案不再拥挤截断。</p>
 */
public final class AiCallHeaderView extends RelativeLayout {

    public interface Listener {
        void onClose();
        void onModelClick(@NonNull View anchor);
    }

    private static final float STATUS_DOT_SIZE_DP = 7f;
    private static final float BUTTON_SIZE_DP = 40f;
    private static final float STATUS_PILL_HEIGHT_DP = 36f;

    private final AiTheme theme;
    private final AppHeaderButton modelButton;
    private final View statusDot;
    private final GradientDrawable statusDotDrawable;
    private final TextView statusText;
    private final TextView durationText;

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
    private AiVoiceModel lastModel;

    public AiCallHeaderView(@NonNull Context context, @NonNull AiTheme theme, @NonNull Listener listener) {
        super(context);
        this.theme = theme;

        int padH = theme.dp(AiTheme.SPACE_L);
        int padV = theme.dp(6f);
        setPadding(padH, padV, padH, padV);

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

        modelButton = new AppHeaderButton(context, theme.base, AppHeaderButton.Style.GLASS)
                .icon(iconForModel(AiVoiceModel.defaultModel()))
                .contentDesc(R.string.ai_call_model_switch_desc)
                .onClick(listener::onModelClick);
        modelButton.setId(View.generateViewId());
        LayoutParams modelParams = new LayoutParams(btnSize, btnSize);
        modelParams.addRule(ALIGN_PARENT_END);
        modelParams.addRule(CENTER_VERTICAL);
        addView(modelButton, modelParams);

        // 中央纯净状态胶囊：左右对称留白充足，长状态文案完整呈现不截断
        LinearLayout centerSlot = new LinearLayout(context);
        centerSlot.setGravity(Gravity.CENTER);
        LayoutParams slotParams = new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, btnSize);
        slotParams.addRule(END_OF, closeButton.getId());
        slotParams.addRule(START_OF, modelButton.getId());
        slotParams.addRule(CENTER_VERTICAL);
        slotParams.setMarginStart(theme.dp(AiTheme.SPACE_S));
        slotParams.setMarginEnd(theme.dp(AiTheme.SPACE_S));
        addView(centerSlot, slotParams);

        LinearLayout centerPill = new LinearLayout(context);
        centerPill.setOrientation(LinearLayout.HORIZONTAL);
        centerPill.setGravity(Gravity.CENTER_VERTICAL);
        centerPill.setBackground(theme.glassSurface(STATUS_PILL_HEIGHT_DP / 2f));
        centerPill.setPadding(theme.dp(12f), 0, theme.dp(12f), 0);

        statusDot = new View(context);
        statusDotDrawable = new GradientDrawable();
        statusDotDrawable.setShape(GradientDrawable.OVAL);
        statusDotDrawable.setColor(theme.brand);
        statusDot.setBackground(statusDotDrawable);
        int dotPx = theme.dp(STATUS_DOT_SIZE_DP);
        centerPill.addView(statusDot, new LinearLayout.LayoutParams(dotPx, dotPx));

        statusText = theme.text(AiTheme.TEXT_SUBHEAD, theme.text1, AiTheme.Weight.MEDIUM);
        statusText.setSingleLine(true);
        statusText.setEllipsize(TextUtils.TruncateAt.END);
        statusText.setText(R.string.ai_call_phase_idle);
        LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        statusParams.leftMargin = theme.dp(7f);
        statusParams.rightMargin = theme.dp(5f);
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
        durParams.leftMargin = theme.dp(5f);
        centerPill.addView(durationText, durParams);

        centerSlot.addView(centerPill, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, theme.dp(STATUS_PILL_HEIGHT_DP)));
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

        int dotColor = resolveDotColor(state);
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

        AiVoiceModel activeModel = state.activeVoiceModel();
        if (activeModel != lastModel) {
            lastModel = activeModel;
            modelButton.icon(iconForModel(activeModel));
            modelButton.setContentDescription(getContext().getString(
                    R.string.ai_call_model_current_desc, activeModel.displayName()));
        }
    }

    @DrawableRes
    static int iconForModel(@NonNull AiVoiceModel model) {
        return switch (model) {
            case CHATGPT -> R.drawable.ic_ai_provider_chatgpt;
            case QWEN -> R.drawable.ic_ai_provider_qwen;
        };
    }

    private int resolveDotColor(@NonNull AiCallUiState state) {
        return switch (state.phase()) {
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
