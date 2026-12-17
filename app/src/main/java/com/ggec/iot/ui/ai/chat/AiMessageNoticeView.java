package com.ggec.iot.ui.ai.chat;

import android.graphics.PorterDuff;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.ColorInt;
import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;

import com.ggec.iot.R;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.ai.common.AiMessages;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.HeightRevealAnimator;
import com.ggec.iot.ui.design.motion.SurfaceEdgeAnimator;
import com.ggec.iot.ui.design.motion.SurfaceEdgeSpec;

/** 回复下方的问题说明：停止、截断、过滤、空回复或错误，以及唯一可执行的恢复动作。 */
final class AiMessageNoticeView extends LinearLayout {

    interface Listener {
        void onContinue();
        void onRetry();
    }

    private final AiTheme theme;
    private final Listener listener;
    private final ImageView icon;
    private final TextView text;
    private final TextView action;
    private boolean continueAction;

    AiMessageNoticeView(@NonNull AiTheme theme, @NonNull Listener listener) {
        super(theme.context);
        this.theme = theme;
        this.listener = listener;
        setOrientation(VERTICAL);
        setPadding(theme.dp(12), theme.dp(10), theme.dp(12), theme.dp(10));

        LinearLayout row = new LinearLayout(theme.context);
        row.setOrientation(HORIZONTAL);
        icon = theme.icon(R.drawable.ic_ai_warning, theme.warning);
        LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(
                theme.dp(16), theme.dp(16));
        iconParams.topMargin = theme.dp(1);
        row.addView(icon, iconParams);

        LinearLayout texts = new LinearLayout(theme.context);
        texts.setOrientation(VERTICAL);
        text = theme.text(13.5f, theme.text1);
        text.setLineSpacing(theme.dpf(2), 1f);
        texts.addView(text, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams textsParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        textsParams.setMarginStart(theme.dp(8));
        row.addView(texts, textsParams);
        addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        action = theme.text(13, theme.brand, AiTheme.Weight.MEDIUM);
        action.setPadding(theme.dp(12), theme.dp(6), theme.dp(12), theme.dp(6));
        LinearLayout.LayoutParams actionParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actionParams.topMargin = theme.dp(8);
        addView(action, actionParams);
        action.setClickable(true);
        action.setFocusable(true);
        AppMotion.attachPressFeedback(action, AppTokens.PRESS_SCALE_PILL);
        action.setOnClickListener(view -> {
            if (continueAction) {
                listener.onContinue();
            } else {
                listener.onRetry();
            }
        });
    }

    void bind(@NonNull AiMessageUi message) {
        bind(message, false);
    }

    void bind(@NonNull AiMessageUi message, boolean animate) {
        if (message.notice() == AiMessageUi.Notice.NONE) {
            HeightRevealAnimator.setExpanded(this, false, animate);
            return;
        }
        NoticeStyle style = styleFor(message);
        SurfaceEdgeAnimator.apply(this,
                SurfaceEdgeSpec.rounded(style.soft, 0, 0f, theme.base.dpf(12f), 0f),
                animate);
        icon.setImageResource(style.icon);
        icon.setColorFilter(style.accent, PorterDuff.Mode.SRC_IN);
        text.setText(style.text);
        boolean showAction = style.offerContinue || style.offerRetry;
        action.setVisibility(showAction ? VISIBLE : GONE);
        continueAction = style.offerContinue;
        if (showAction) {
            action.setText(style.offerContinue ? R.string.ai_continue : R.string.ai_retry);
            action.setTextColor(style.accent == theme.text3 ? theme.brand : style.accent);
            action.setBackground(theme.pressable(theme.rounded(theme.card, 14), 14));
        }
        HeightRevealAnimator.setExpanded(this, true, animate);
    }

    @NonNull
    private NoticeStyle styleFor(@NonNull AiMessageUi message) {
        return switch (message.notice()) {
            case STOPPED -> new NoticeStyle(theme.fill, theme.text3, R.drawable.ic_ai_stop,
                    theme.context.getString(R.string.ai_problem_stopped), false, false);
            case TRUNCATED -> new NoticeStyle(theme.warningSoft, theme.warning,
                    R.drawable.ic_ai_warning,
                    theme.context.getString(R.string.ai_problem_truncated),
                    message.canContinue(), false);
            case FILTERED -> new NoticeStyle(theme.warningSoft, theme.warning,
                    R.drawable.ic_ai_shield,
                    theme.context.getString(R.string.ai_problem_filtered), false, false);
            case EMPTY -> new NoticeStyle(theme.fill, theme.text3, R.drawable.ic_ai_warning,
                    theme.context.getString(R.string.ai_problem_empty),
                    false, message.canRegenerate());
            // NONE 在 bind() 里已经返回、不会走到这里；和 ERROR 同形，但枚举必须逐个列全。
            case NONE, ERROR -> new NoticeStyle(theme.alertSoft, theme.alert,
                    R.drawable.ic_ai_warning,
                    message.failureKind() == null
                            ? theme.context.getString(R.string.ai_failure_unknown)
                            : theme.context.getString(AiMessages.failure(message.failureKind())),
                    false, message.canRegenerate());
        };
    }

    private record NoticeStyle(@ColorInt int soft, @ColorInt int accent,
                               @DrawableRes int icon, @NonNull String text,
                               boolean offerContinue, boolean offerRetry) {
    }
}
