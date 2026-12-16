package com.ggec.iot.ui.ai.chat;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.R;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.design.AppTokens;

/**
 * 助手回复的思考过程手风琴：思考中显示品牌呼吸脉冲点，展开后带左侧极光时间轴。
 */
final class AiReasoningView extends LinearLayout {

    private final AiTheme theme;
    private final AiMessageActions actions;
    private final View statusDot;
    private final TextView title;
    private final ImageView chevron;
    private final LinearLayout bodyRow;
    private final TextView body;
    @Nullable
    private ObjectAnimator pulse;
    private boolean lastThinking;
    private String shown = "";
    @Nullable
    private String messageId;

    AiReasoningView(@NonNull AiTheme theme, @NonNull AiMessageActions actions) {
        super(theme.context);
        this.theme = theme;
        this.actions = actions;
        setOrientation(VERTICAL);

        LinearLayout header = new LinearLayout(theme.context);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setOnClickListener(view -> {
            if (messageId != null) {
                actions.onToggleReasoning(messageId);
            }
        });

        statusDot = new View(theme.context);
        statusDot.setBackground(theme.circle(theme.brand));
        int dotSize = theme.dp(7f);
        LayoutParams dotLp = new LayoutParams(dotSize, dotSize);
        dotLp.setMarginEnd(theme.dp(AppTokens.SPACE_8));
        header.addView(statusDot, dotLp);

        title = theme.text(AiTheme.TEXT_SUBHEAD, theme.text2, AiTheme.Weight.MEDIUM);
        header.addView(title, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        chevron = theme.icon(R.drawable.ic_ai_chevron_down, theme.text3);
        header.addView(chevron, new LayoutParams(
                theme.dp(AiTheme.SPACE_L), theme.dp(AiTheme.SPACE_L)));
        addView(header, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        bodyRow = new LinearLayout(theme.context);
        bodyRow.setOrientation(HORIZONTAL);
        LayoutParams bodyRowParams = new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bodyRowParams.topMargin = theme.dp(AppTokens.SPACE_10);

        View timelineBar = new View(theme.context);
        timelineBar.setBackground(theme.gradient(theme.aiGlowStart, theme.aiGlowMid, 2f));
        LayoutParams barLp = new LayoutParams(theme.dp(2.5f), ViewGroup.LayoutParams.MATCH_PARENT);
        barLp.setMarginStart(theme.dp(2f));
        barLp.setMarginEnd(theme.dp(AppTokens.SPACE_10));
        bodyRow.addView(timelineBar, barLp);

        body = theme.text(AiTheme.TEXT_SUBHEAD, theme.text2);
        body.setLineSpacing(theme.dpf(3f), 1f);
        bodyRow.addView(body, new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        addView(bodyRow, bodyRowParams);
    }

    void bind(@NonNull AiMessageUi message) {
        messageId = message.id();
        String reasoning = message.reasoning();
        if (reasoning == null) {
            setVisibility(GONE);
            updatePulse(false);
            shown = "";
            return;
        }
        setVisibility(VISIBLE);
        boolean thinking = message.streaming() && message.text().isEmpty();
        boolean expanded = message.reasoningExpanded();
        title.setText(thinking ? R.string.ai_reasoning_thinking : R.string.ai_reasoning_title);
        statusDot.setBackground(theme.circle(thinking ? theme.brand : theme.text3));
        updatePulse(thinking);

        bodyRow.setVisibility(expanded ? VISIBLE : GONE);
        chevron.animate().rotation(expanded ? 180f : 0f).setDuration(AiTheme.DURATION_S).start();
        setBackground(expanded
                ? theme.roundedStroke(theme.fill, AiTheme.RADIUS_SHEET, theme.cardStroke, 1f)
                : theme.roundedStroke(theme.cardElevated, AppTokens.RADIUS_PILL, theme.cardStroke, 1f));
        int insetX = theme.dp(AiTheme.SPACE_M);
        int insetY = expanded ? theme.dp(AiTheme.SPACE_M) : theme.dp(7f);
        if (getPaddingLeft() != insetX || getPaddingTop() != insetY) {
            setPadding(insetX, insetY, insetX, insetY);
        }
        if (expanded && !reasoning.equals(shown)) {
            body.setText(reasoning.strip());
            shown = reasoning;
        }
    }

    @Override
    protected void onDetachedFromWindow() {
        updatePulse(false);
        super.onDetachedFromWindow();
    }

    private void updatePulse(boolean thinking) {
        if (thinking == lastThinking) {
            return;
        }
        lastThinking = thinking;
        if (pulse != null) {
            pulse.cancel();
            pulse = null;
        }
        if (!thinking) {
            statusDot.setAlpha(1f);
            return;
        }
        pulse = ObjectAnimator.ofFloat(statusDot, View.ALPHA, 1f, 0.3f);
        pulse.setDuration(750L);
        pulse.setRepeatCount(ValueAnimator.INFINITE);
        pulse.setRepeatMode(ValueAnimator.REVERSE);
        pulse.start();
    }
}
