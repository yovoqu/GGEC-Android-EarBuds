package com.ggec.iot.ui.ai.call;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.os.SystemClock;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.R;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.AppMotionSpecs;

/**
 * 中央 AI 形象手势与交互提示控制器：
 * 独立负责按住发即时消息、上滑取消、短按打断、微弹性按压缩放及底部语境提示胶囊显隐。
 */
final class AiCallOrbTouchController {

    interface Callbacks {
        void onInterrupt();
        void onBeginInstantMessage();
        void onCommitInstantMessage();
        void onCancelInstantMessage();
        void onPressScaleChanged(float pressScale);
    }

    private static final float SLIDE_CANCEL_THRESHOLD_DP = 64f;
    private static final long MIN_INSTANT_HOLD_MS = 200L;

    private final AiTheme theme;
    private final View orbView;
    private final TextView hintView;
    private final Callbacks callbacks;

    @Nullable
    private AiCallUiState latestState;
    @Nullable
    private ValueAnimator pressAnimator;
    private float pressScale = 1f;
    private boolean desiredHintVisible;
    private boolean subtitleExpanded;
    private boolean instantPressActive;
    private boolean slideCancelling;
    private float pressDownY;
    private long pressDownUptimeMs;

    AiCallOrbTouchController(
            @NonNull AiTheme theme,
            @NonNull View orbView,
            @NonNull TextView hintView,
            @NonNull Callbacks callbacks) {
        this.theme = theme;
        this.orbView = orbView;
        this.hintView = hintView;
        this.callbacks = callbacks;
        this.orbView.setOnTouchListener(this::handleTouch);
    }

    void onStateRendered(@NonNull AiCallUiState state, boolean hasError, boolean animate) {
        latestState = state;
        if (hasError) {
            setHintVisible(false, animate);
        } else if (!instantPressActive) {
            renderIdleHintForState(state, animate);
        }
    }

    void setSubtitleExpanded(boolean expanded, boolean animate) {
        if (subtitleExpanded != expanded) {
            subtitleExpanded = expanded;
            applyEffectiveHintVisibility(animate);
        }
    }

    void cancel() {
        if (pressAnimator != null) {
            pressAnimator.cancel();
            pressAnimator = null;
        }
    }

    private boolean handleTouch(@NonNull View v, @NonNull MotionEvent event) {
        AiCallUiState state = latestState;
        if (state == null || !state.live()
                || state.phase() == AiCallUiState.Phase.CONNECTING
                || state.phase() == AiCallUiState.Phase.RECONNECTING) {
            return false;
        }
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (v.getParent() != null) {
                v.getParent().requestDisallowInterceptTouchEvent(true);
            }
            instantPressActive = true;
            slideCancelling = false;
            pressDownY = event.getY();
            pressDownUptimeMs = SystemClock.uptimeMillis();
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            animatePressScale(0.94f, 120L);
            hintView.setTextColor(theme.text1);
            hintView.setText(R.string.ai_call_release_to_send_hint);
            setHintVisible(true, true);
            callbacks.onBeginInstantMessage();
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            if (!instantPressActive) {
                return false;
            }
            boolean cancelNow = (pressDownY - event.getY()) > theme.dp(SLIDE_CANCEL_THRESHOLD_DP);
            if (cancelNow != slideCancelling) {
                slideCancelling = cancelNow;
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                hintView.setTextColor(cancelNow ? theme.alert : theme.text1);
                hintView.setText(cancelNow
                        ? R.string.ai_call_slide_cancel_hint
                        : R.string.ai_call_release_to_send_hint);
            }
            return true;
        }
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            if (!instantPressActive) {
                return false;
            }
            boolean shouldCancel = action == MotionEvent.ACTION_CANCEL || slideCancelling;
            long heldMs = SystemClock.uptimeMillis() - pressDownUptimeMs;
            instantPressActive = false;
            slideCancelling = false;
            animatePressScale(1f, 160L);
            hintView.setTextColor(theme.text3);
            if (shouldCancel) {
                callbacks.onCancelInstantMessage();
            } else if (heldMs < MIN_INSTANT_HOLD_MS) {
                callbacks.onCancelInstantMessage();
                if (latestState != null && latestState.interruptible()) {
                    callbacks.onInterrupt();
                }
            } else {
                callbacks.onCommitInstantMessage();
            }
            if (latestState != null) {
                renderIdleHintForState(latestState, true);
            }
            return true;
        }
        return false;
    }

    private void renderIdleHintForState(@NonNull AiCallUiState state, boolean animate) {
        hintView.setTextColor(theme.text3);
        if (state.phase() == AiCallUiState.Phase.ENDED) {
            hintView.setText(R.string.ai_call_ended_hint);
            setHintVisible(true, animate);
        } else if (state.phase() == AiCallUiState.Phase.PAUSED) {
            hintView.setText(R.string.ai_call_paused_hint);
            setHintVisible(true, animate);
        } else if (state.phase() == AiCallUiState.Phase.CONNECTED_READY) {
            hintView.setText(R.string.ai_call_press_to_send_hint);
            setHintVisible(true, animate);
        } else if (state.phase() == AiCallUiState.Phase.SILENT_LISTENING) {
            hintView.setText(state.visualStreamActive()
                    ? R.string.ai_call_visual_ambient_hint
                    : R.string.ai_call_ambient_hint);
            setHintVisible(true, animate);
        } else if (state.phase() == AiCallUiState.Phase.SPEAKING && state.interruptible()) {
            hintView.setText(R.string.ai_call_interrupt_hint);
            setHintVisible(true, animate);
        } else if (state.phase() == AiCallUiState.Phase.LISTENING) {
            hintView.setText(R.string.ai_call_free_talk_hint);
            setHintVisible(true, animate);
        } else {
            setHintVisible(false, animate);
        }
    }

    private void setHintVisible(boolean show, boolean animate) {
        desiredHintVisible = show;
        applyEffectiveHintVisibility(animate);
    }

    private void applyEffectiveHintVisibility(boolean animate) {
        boolean effective = desiredHintVisible && (instantPressActive || !subtitleExpanded);
        AppMotion.setVisibilityFadeInvisible(hintView, effective, animate, false);
        if (effective) {
            hintView.setAlpha(0.92f);
        }
    }

    private void animatePressScale(float targetScale, long durationMs) {
        cancel();
        if (!orbView.isAttachedToWindow() || !ValueAnimator.areAnimatorsEnabled() || durationMs <= 0L) {
            pressScale = targetScale;
            callbacks.onPressScaleChanged(pressScale);
            return;
        }
        float startScale = pressScale;
        ValueAnimator anim = ValueAnimator.ofFloat(startScale, targetScale);
        anim.setDuration(durationMs);
        anim.setInterpolator(AppMotionSpecs.Curves.EMPHASIZED_DECELERATE);
        anim.addUpdateListener(a -> {
            pressScale = (float) a.getAnimatedValue();
            callbacks.onPressScaleChanged(pressScale);
        });
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                if (pressAnimator == animation) {
                    pressAnimator = null;
                }
            }
        });
        pressAnimator = anim;
        anim.start();
    }
}
