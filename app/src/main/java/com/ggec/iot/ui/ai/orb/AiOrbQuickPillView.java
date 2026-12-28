package com.ggec.iot.ui.ai.orb;

import android.content.Context;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.core.graphics.ColorUtils;

import com.ggec.iot.R;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.design.AppTokens;

/**
 * 悬浮球长按（420ms）呼出的轻量快捷操作胶囊：[暂停/继续 | 静音/取消静音 | 打断 | 结束]。
 */
final class AiOrbQuickPillView extends LinearLayout {

    interface ActionListener {
        void onTogglePause();

        void onToggleMute();

        void onInterrupt();

        void onStopSession();
    }

    private final AiTheme theme;
    private final TextView pauseBtn;
    private final TextView muteBtn;

    AiOrbQuickPillView(
            @NonNull Context context,
            @NonNull AiTheme theme,
            @NonNull ActionListener listener) {
        super(context);
        this.theme = theme;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setPadding(theme.dp(8f), theme.dp(6f), theme.dp(8f), theme.dp(6f));
        setElevation(theme.dpf(10f));

        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ColorUtils.setAlphaComponent(theme.cardElevated, 0xF5));
        bg.setCornerRadius(theme.dpf(20f));
        bg.setStroke(Math.max(1, theme.dp(1f)), theme.brandBorder);
        setBackground(bg);

        pauseBtn = makeActionChip(context.getString(R.string.ai_orb_action_pause), theme.text1);
        pauseBtn.setOnClickListener(v -> {
            hide();
            listener.onTogglePause();
        });
        addView(pauseBtn);

        muteBtn = makeActionChip(context.getString(R.string.ai_orb_action_mute), theme.text1);
        muteBtn.setOnClickListener(v -> {
            hide();
            listener.onToggleMute();
        });
        addView(muteBtn);

        TextView interruptBtn = makeActionChip(context.getString(R.string.ai_orb_action_interrupt), theme.brand);
        interruptBtn.setOnClickListener(v -> {
            hide();
            listener.onInterrupt();
        });
        addView(interruptBtn);

        TextView stopBtn = makeActionChip(context.getString(R.string.ai_orb_action_stop), 0xFFD94A38);
        stopBtn.setOnClickListener(v -> {
            hide();
            listener.onStopSession();
        });
        addView(stopBtn);

        setVisibility(GONE);
    }

    void show(boolean currentlyMuted, boolean currentlyPaused) {
        pauseBtn.setText(getContext().getString(
                currentlyPaused ? R.string.ai_orb_action_resume : R.string.ai_orb_action_pause));
        muteBtn.setText(getContext().getString(
                currentlyMuted ? R.string.ai_orb_action_unmute : R.string.ai_orb_action_mute));
        animate().cancel();
        setAlpha(0f);
        setScaleX(0.88f);
        setScaleY(0.88f);
        setVisibility(VISIBLE);
        animate().alpha(1f).scaleX(1f).scaleY(1f)
                .setDuration(AppTokens.DURATION_FAST)
                .start();
    }

    void hide() {
        if (getVisibility() != VISIBLE) {
            return;
        }
        animate().cancel();
        animate().alpha(0f).scaleX(0.88f).scaleY(0.88f)
                .setDuration(AppTokens.DURATION_FAST)
                .withEndAction(() -> setVisibility(GONE))
                .start();
    }

    boolean isShowing() {
        return getVisibility() == VISIBLE;
    }

    private TextView makeActionChip(@NonNull String label, int textColor) {
        TextView tv = theme.text(12f, textColor, AiTheme.Weight.MEDIUM);
        tv.setText(label);
        tv.setSingleLine(true);
        tv.setPadding(theme.dp(9f), theme.dp(6f), theme.dp(9f), theme.dp(6f));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(theme.dp(2f));
        tv.setLayoutParams(lp);
        return tv;
    }
}
