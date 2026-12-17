package com.ggec.iot.ui.ai.history;

import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;

import com.ggec.iot.R;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.design.AppHeaderButton;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.AppMotionSpecs;
import com.ggec.iot.ui.design.motion.ScrollEdgeController;

/** 历史面板页头：页名、新建和关闭。统一采用 {@link AppHeaderButton} 圆形微质感按键。 */
final class AiHistoryHeaderView {

    private final LinearLayout view;
    private final AppHeaderButton newChat;
    private final View hairline;

    AiHistoryHeaderView(@NonNull AppCompatActivity activity, @NonNull AiTheme theme,
                        @NonNull Runnable onNew, @NonNull Runnable onClose) {
        view = new LinearLayout(activity);
        view.setOrientation(LinearLayout.VERTICAL);

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(theme.dp(AiTheme.HEADER_HEIGHT));
        row.setPadding(theme.dp(AiTheme.PAGE_INSET), 0, theme.dp(AiTheme.PAGE_INSET), 0);

        TextView title = theme.text(AiTheme.TEXT_HEADLINE, theme.text1, AiTheme.Weight.MEDIUM);
        title.setText(R.string.ai_history_panel_title);
        row.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        newChat = new AppHeaderButton(activity, theme.base, AppHeaderButton.Style.NEUTRAL)
                .icon(R.drawable.ic_ai_edit)
                .contentDesc(R.string.ai_history_new_chat)
                .onClick(ignored -> onNew.run());
        LinearLayout.LayoutParams newChatParams = newChat.createLinearLayoutParams();
        newChatParams.setMarginEnd(theme.dp(AiTheme.SPACE_S));
        row.addView(newChat, newChatParams);

        AppHeaderButton close = new AppHeaderButton(activity, theme.base, AppHeaderButton.Style.NEUTRAL)
                .icon(R.drawable.ic_ai_close)
                .contentDesc(R.string.ai_history_close)
                .onClick(ignored -> onClose.run());
        row.addView(close, close.createLinearLayoutParams());

        view.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        hairline = ScrollEdgeController.createHairline(theme.base);
        view.addView(hairline);
    }

    @NonNull
    View view() {
        return view;
    }

    void setNewChatVisible(boolean visible) {
        AppMotion.setVisibilityScaleFade(newChat, visible,
                view.isAttachedToWindow() && view.isLaidOut());
    }

    void setScrollEdgeFraction(float fraction) {
        hairline.setAlpha(AppMotionSpecs.clamp01(fraction));
    }
}
