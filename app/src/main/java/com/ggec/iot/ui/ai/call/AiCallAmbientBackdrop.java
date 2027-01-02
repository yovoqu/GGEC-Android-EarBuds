package com.ggec.iot.ui.ai.call;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.graphics.ColorUtils;

import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotionSpecs;

/**
 * 通话页同心极光弥散光晕层：独立管理随通话相位平滑变色的径向光场动效与生命周期。
 */
final class AiCallAmbientBackdrop extends View {

    static final float SIZE_DP = 380f;

    private final AiTheme theme;
    private final GradientDrawable glowDrawable;
    @Nullable
    private AiCallUiState.Phase renderedPhase;
    @Nullable
    private ValueAnimator animator;
    private int currentGlowColor;
    private int currentGlowAlpha;

    AiCallAmbientBackdrop(@NonNull Context context, @NonNull AiTheme theme) {
        super(context);
        this.theme = theme;
        setAlpha(0.75f);
        currentGlowColor = theme.base.idleAura;
        currentGlowAlpha = 0x26;
        glowDrawable = theme.radialGlow(
                ColorUtils.setAlphaComponent(currentGlowColor, currentGlowAlpha), SIZE_DP);
        setBackground(glowDrawable);
        render(AiCallUiState.Phase.IDLE);
    }

    void render(@NonNull AiCallUiState.Phase phase) {
        if (phase == renderedPhase) {
            return;
        }
        renderedPhase = phase;
        int targetColor = resolveColor(phase);
        int targetAlpha = resolveAlpha(phase);

        cancel();
        if (!isAttachedToWindow() || !isLaidOut()) {
            applyImmediate(targetColor, targetAlpha);
            return;
        }

        int startColor = currentGlowColor;
        int startAlpha = currentGlowAlpha;
        ValueAnimator next = ValueAnimator.ofFloat(0f, 1f);
        next.setDuration(AppTokens.DURATION_EMPHASIS);
        next.setInterpolator(AppMotionSpecs.Curves.STANDARD);
        final boolean[] cancelled = {false};
        next.addUpdateListener(anim -> {
            float f = (float) anim.getAnimatedValue();
            applyImmediate(
                    AppMotionSpecs.lerpColor(startColor, targetColor, f),
                    AppMotionSpecs.lerpInt(startAlpha, targetAlpha, f));
        });
        next.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationCancel(Animator animation) {
                cancelled[0] = true;
            }

            @Override
            public void onAnimationEnd(Animator animation) {
                if (animator == animation) {
                    animator = null;
                }
                if (!cancelled[0]) {
                    applyImmediate(targetColor, targetAlpha);
                }
            }
        });
        animator = next;
        next.start();
    }

    void cancel() {
        if (animator != null) {
            animator.cancel();
            animator = null;
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        cancel();
        super.onDetachedFromWindow();
    }

    private void applyImmediate(int color, int alpha) {
        currentGlowColor = color;
        currentGlowAlpha = alpha;
        int center = ColorUtils.setAlphaComponent(color, alpha);
        glowDrawable.setColors(new int[]{center, center & 0x00FFFFFF});
    }

    private int resolveColor(@NonNull AiCallUiState.Phase phase) {
        return switch (phase) {
            case CONNECTED_READY -> 0xFF2CE5A7;
            case LISTENING -> theme.callPalette(AiTheme.CallPhase.LISTENING).auraGlow();
            case SILENT_LISTENING -> 0xFF38B6C8;
            case SPEAKING -> theme.callPalette(AiTheme.CallPhase.SPEAKING).auraGlow();
            case THINKING -> theme.callPalette(AiTheme.CallPhase.THINKING).auraGlow();
            case CONNECTING, WAKING -> theme.callPalette(AiTheme.CallPhase.CONNECTING).auraGlow();
            case RECONNECTING -> theme.warning;
            case ERROR, PERMISSION_DENIED -> theme.alert;
            case IDLE, STANDBY, MUTED, PAUSED, ENDED -> theme.base.idleAura;
        };
    }

    private static int resolveAlpha(@NonNull AiCallUiState.Phase phase) {
        return switch (phase) {
            case IDLE, STANDBY, MUTED, PAUSED, ENDED -> 0x20;
            case CONNECTED_READY -> 0x34;
            case SILENT_LISTENING -> 0x2E;
            default -> 0x3D;
        };
    }
}
