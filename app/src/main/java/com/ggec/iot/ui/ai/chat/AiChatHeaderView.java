package com.ggec.iot.ui.ai.chat;

import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AppCompatActivity;

import com.ggec.iot.R;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.design.AppHeaderButton;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.AppMotionSpecs;
import com.ggec.iot.ui.design.motion.HeightRevealAnimator;
import com.ggec.iot.ui.design.motion.LayoutBoundsChoreographer;
import com.ggec.iot.ui.design.motion.ScrollEdgeController;

/**
 * 对话页页头：返回、历史、标题与当前模型胶囊、语音通话与更多。
 * 全面采用统一组件 {@link AppHeaderButton}。
 */
final class AiChatHeaderView extends LinearLayout {

    interface Listener {
        void onBack();
        void onHistory();
        void onCall();
        void onMore();
    }

    private final LinearLayout titleCol;
    private final AppHeaderButton callButton;
    private final View moreAnchor;
    private final TextView modelPill;
    private final View rule;

    AiChatHeaderView(@NonNull AppCompatActivity activity, @NonNull AiTheme theme,
                     @NonNull Listener listener) {
        super(activity);
        setOrientation(VERTICAL);

        LinearLayout header = new LinearLayout(activity);
        header.setOrientation(HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setMinimumHeight(theme.dp(AiTheme.HEADER_HEIGHT));
        header.setPadding(theme.dp(AiTheme.PAGE_INSET), theme.dp(AiTheme.SPACE_XS),
                theme.dp(AiTheme.PAGE_INSET), 0);

        AppHeaderButton back = new AppHeaderButton(activity, theme.base, AppHeaderButton.Style.NEUTRAL)
                .icon(R.drawable.ic_ai_back)
                .contentDesc(R.string.ai_call_close)
                .onClick(v -> listener.onBack());
        LayoutParams backParams = back.createLinearLayoutParams();
        backParams.setMarginEnd(theme.dp(AiTheme.SPACE_S));
        header.addView(back, backParams);

        AppHeaderButton history = new AppHeaderButton(activity, theme.base, AppHeaderButton.Style.NEUTRAL)
                .icon(R.drawable.ic_ai_history)
                .contentDesc(R.string.ai_history_entry)
                .onClick(v -> listener.onHistory());
        header.addView(history, history.createLinearLayoutParams());

        titleCol = new LinearLayout(activity);
        titleCol.setOrientation(VERTICAL);
        titleCol.setGravity(Gravity.CENTER_VERTICAL);
        LayoutParams titleColParams = new LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleColParams.setMarginStart(theme.dp(AiTheme.SPACE_M));
        titleColParams.setMarginEnd(theme.dp(AiTheme.SPACE_S));

        TextView title = theme.text(AiTheme.TEXT_TITLE, theme.text1, AiTheme.Weight.MEDIUM);
        title.setText(R.string.device_entry_ai_chat);
        title.setSingleLine(true);
        title.setEllipsize(TextUtils.TruncateAt.END);
        titleCol.addView(title, new LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        modelPill = theme.text(AppTokens.TEXT_MICRO, theme.text3, AiTheme.Weight.MEDIUM);
        modelPill.setSingleLine(true);
        modelPill.setEllipsize(TextUtils.TruncateAt.END);
        modelPill.setVisibility(GONE);
        LayoutParams pillParams = new LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pillParams.topMargin = theme.dp(2f);
        titleCol.addView(modelPill, pillParams);
        header.addView(titleCol, titleColParams);

        callButton = new AppHeaderButton(activity, theme.base, AppHeaderButton.Style.BRAND)
                .icon(R.drawable.ic_ai_call_entry)
                .contentDesc(R.string.ai_call_entry)
                .onClick(v -> listener.onCall());
        LayoutParams callParams = callButton.createLinearLayoutParams();
        callParams.setMarginEnd(theme.dp(AiTheme.SPACE_S));
        header.addView(callButton, callParams);

        AppHeaderButton more = new AppHeaderButton(activity, theme.base, AppHeaderButton.Style.NEUTRAL)
                .icon(R.drawable.ic_ai_more)
                .contentDesc(R.string.ai_more_entry)
                .onClick(v -> listener.onMore());
        header.addView(more, more.createLinearLayoutParams());
        moreAnchor = more;
        addView(header, new LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        rule = ScrollEdgeController.createHairline(theme.base);
        addView(rule);
    }

    @NonNull
    View moreAnchor() {
        return moreAnchor;
    }

    void setCallVisible(boolean visible) {
        AppMotion.setVisibilityScaleFade(callButton, visible,
                isAttachedToWindow() && isLaidOut());
    }

    void setModelLabel(@Nullable String label) {
        boolean visible = label != null && !label.isBlank();
        if (visible && !label.contentEquals(modelPill.getText())) {
            modelPill.setText(label);
        }
        boolean animate = isAttachedToWindow() && isLaidOut();
        if (animate && (modelPill.getVisibility() == VISIBLE) != visible) {
            LayoutBoundsChoreographer.beginBoundsTransition(titleCol, AppTokens.DURATION_EDGE);
        }
        HeightRevealAnimator.setExpanded(modelPill, visible, animate, AppTokens.DURATION_EDGE);
    }

    void setScrollEdgeFraction(float fraction) {
        float clamped = AppMotionSpecs.clamp01(fraction);
        if (rule.getAlpha() != clamped) {
            rule.animate().cancel();
            rule.setAlpha(clamped);
        }
    }

    void setRuleVisible(boolean visible) {
        float target = visible ? 1f : 0f;
        if (rule.getAlpha() != target) {
            rule.animate().cancel();
            rule.animate().alpha(target).setDuration(AiTheme.DURATION_M).start();
        }
    }
}
