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
import com.ggec.iot.ui.design.motion.AppMotionSpecs;
import com.ggec.iot.ui.design.motion.HeightRevealAnimator;
import com.ggec.iot.ui.design.motion.SurfaceEdgeAnimator;
import com.ggec.iot.ui.design.motion.SurfaceEdgeSpec;

import java.util.Objects;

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
    @Nullable
    private String boundMessageId;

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
        boolean sameMessage = Objects.equals(message.id(), boundMessageId);
        boundMessageId = message.id();
        messageId = message.id();
        String reasoning = message.reasoning();
        if (reasoning == null) {
            HeightRevealAnimator.setExpanded(bodyRow, false, false);
            setVisibility(GONE);
            updatePulse(false);
            shown = "";
            return;
        }
        setVisibility(VISIBLE);
        boolean thinking = message.streaming() && message.text().isEmpty();
        boolean expanded = message.reasoningExpanded();
        boolean animate = sameMessage && isAttachedToWindow() && isLaidOut();

        title.setText(thinking ? R.string.ai_reasoning_thinking : R.string.ai_reasoning_title);
        SurfaceEdgeAnimator.apply(statusDot,
                SurfaceEdgeSpec.oval(thinking ? theme.brand : theme.text3, 0, 0f, 0f),
                animate);
        updatePulse(thinking);

        if (expanded && !reasoning.equals(shown)) {
            body.setText(reasoning.strip());
            shown = reasoning;
        }

        int insetX = theme.dp(AiTheme.SPACE_M);
        int insetY = expanded ? theme.dp(AiTheme.SPACE_M) : theme.dp(8f);
        if (getPaddingLeft() != insetX || getPaddingTop() != insetY) {
            setPadding(insetX, insetY, insetX, insetY);
        }

        HeightRevealAnimator.setExpanded(bodyRow, expanded, animate, AppTokens.DURATION_EDGE);
        chevron.animate().cancel();
        if (animate) {
            chevron.animate()
                    .rotation(expanded ? 180f : 0f)
                    .setDuration(AppTokens.DURATION_EDGE)
                    .setInterpolator(AppMotionSpecs.Curves.STANDARD)
                    .start();
        } else {
            chevron.setRotation(expanded ? 180f : 0f);
        }

        int fillColor = expanded ? theme.fill : theme.cardElevated;
        int strokeColor = (expanded && thinking) ? theme.base.brandBorder : theme.cardStroke;
        float strokeDp = (expanded && thinking) ? 1.25f : 1f;
        float radiusDp = expanded ? AiTheme.RADIUS_SHEET : 20f;
        SurfaceEdgeSpec edgeSpec = SurfaceEdgeSpec.rounded(
                fillColor,
                strokeColor,
                Math.max(1f, theme.base.dpf(strokeDp)),
                theme.base.dpf(radiusDp),
                0f);
        SurfaceEdgeAnimator.apply(this, edgeSpec, animate, AppTokens.DURATION_EDGE);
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
