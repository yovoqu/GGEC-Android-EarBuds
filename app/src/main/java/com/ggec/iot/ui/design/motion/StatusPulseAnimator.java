package com.ggec.iot.ui.design.motion;

import android.animation.ObjectAnimator;
import android.animation.PropertyValuesHolder;
import android.animation.ValueAnimator;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.R;

/**
 * 状态圆点呼吸脉冲控制器：用于连接中、扫描中、录音中等活跃状态点的轻呼吸反馈。
 *
 * <p>自动监听窗口附着状态，离屏即取消动画、回屏按活跃态恢复，并保证停止时复原缩放与透明度。</p>
 */
public final class StatusPulseAnimator {

    private static final long PULSE_DURATION_MS = 900L;

    private StatusPulseAnimator() {
    }

    public static void setPulsing(@NonNull View target, boolean pulsing) {
        PulseState state = obtainState(target);
        if (state.active == pulsing) {
            if (pulsing && target.isAttachedToWindow()
                    && (state.animator == null || !state.animator.isRunning())) {
                start(target, state);
            }
            return;
        }
        state.active = pulsing;
        if (pulsing) {
            if (target.isAttachedToWindow()) {
                start(target, state);
            }
        } else {
            stop(target, state);
        }
    }

    private static void start(@NonNull View target, @NonNull PulseState state) {
        if (!ValueAnimator.areAnimatorsEnabled()) {
            reset(target);
            return;
        }
        if (state.animator != null) {
            state.animator.cancel();
            state.animator = null;
        }
        ObjectAnimator animator = ObjectAnimator.ofPropertyValuesHolder(
                target,
                PropertyValuesHolder.ofFloat(View.SCALE_X, 0.84f, 1.24f),
                PropertyValuesHolder.ofFloat(View.SCALE_Y, 0.84f, 1.24f),
                PropertyValuesHolder.ofFloat(View.ALPHA, 0.48f, 1.0f));
        animator.setDuration(PULSE_DURATION_MS);
        animator.setRepeatCount(ValueAnimator.INFINITE);
        animator.setRepeatMode(ValueAnimator.REVERSE);
        animator.setInterpolator(new AccelerateDecelerateInterpolator());
        state.animator = animator;
        animator.start();
    }

    private static void stop(@NonNull View target, @NonNull PulseState state) {
        if (state.animator != null) {
            state.animator.cancel();
            state.animator = null;
        }
        reset(target);
    }

    private static void reset(@NonNull View target) {
        target.setScaleX(1f);
        target.setScaleY(1f);
        target.setAlpha(1f);
    }

    @NonNull
    private static PulseState obtainState(@NonNull View target) {
        Object existing = target.getTag(R.id.tag_pulse_animator);
        if (existing instanceof PulseState state) {
            return state;
        }
        PulseState created = new PulseState();
        target.setTag(R.id.tag_pulse_animator, created);
        target.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override
            public void onViewAttachedToWindow(@NonNull View v) {
                if (created.active) {
                    start(v, created);
                }
            }

            @Override
            public void onViewDetachedFromWindow(@NonNull View v) {
                if (created.animator != null) {
                    created.animator.cancel();
                    created.animator = null;
                }
                reset(v);
            }
        });
        return created;
    }

    private static final class PulseState {
        boolean active;
        @Nullable
        ObjectAnimator animator;
    }
}
