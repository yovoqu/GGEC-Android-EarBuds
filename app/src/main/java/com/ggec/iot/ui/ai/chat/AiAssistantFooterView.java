package com.ggec.iot.ui.ai.chat;

import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;

import com.ggec.iot.R;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.ai.common.AiFormat;
import com.ggec.iot.ui.design.AppTokens;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.HeightRevealAnimator;

/** 助手回复的底部动作与统计：复制、重试、删除和耗时/速率/token。 */
final class AiAssistantFooterView extends LinearLayout {

    interface Listener {
        void onCopy(@NonNull String text);
        void onRegenerate();
        void onDelete(@NonNull String messageId);
    }

    private final AiTheme theme;
    private final Listener listener;
    private final ImageView copy;
    private final ImageView regenerate;
    private final ImageView delete;
    private final TextView meta;
    @Nullable
    private AiMessageUi message;

    AiAssistantFooterView(@NonNull AiTheme theme, @NonNull Listener listener) {
        super(theme.context);
        this.theme = theme;
        this.listener = listener;
        setOrientation(HORIZONTAL);
        setGravity(Gravity.CENTER_VERTICAL);

        copy = button(R.drawable.ic_ai_copy, R.string.ai_copy);
        regenerate = button(R.drawable.ic_ai_refresh, R.string.ai_action_regenerate);
        delete = button(R.drawable.ic_ai_delete, R.string.ai_delete);
        addView(copy);
        addView(regenerate);
        View gap = new View(theme.context);
        addView(gap, new LinearLayout.LayoutParams(theme.dp(12), 1));
        addView(delete);

        meta = theme.text(12, theme.text3);
        meta.setGravity(Gravity.END);
        meta.setSingleLine(true);
        LinearLayout.LayoutParams metaParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        metaParams.setMarginStart(theme.dp(8));
        addView(meta, metaParams);

        copy.setOnClickListener(view -> {
            if (message != null) {
                listener.onCopy(message.text());
            }
        });
        regenerate.setOnClickListener(view -> listener.onRegenerate());
        delete.setOnClickListener(view -> {
            if (message != null) {
                listener.onDelete(message.id());
            }
        });
    }

    void bind(@NonNull AiMessageUi next) {
        bind(next, false);
    }

    void bind(@NonNull AiMessageUi next, boolean animate) {
        message = next;
        boolean showCopy = !next.text().isEmpty();
        boolean showRegenerate = next.canRegenerate()
                && next.notice() != AiMessageUi.Notice.ERROR
                && next.notice() != AiMessageUi.Notice.EMPTY;
        boolean showDelete = next.canDelete();
        boolean visible = !next.streaming() && (showCopy || showRegenerate || showDelete);
        HeightRevealAnimator.setExpanded(this, visible, animate, AppTokens.DURATION_EDGE);
        copy.setVisibility(showCopy ? VISIBLE : GONE);
        regenerate.setVisibility(showRegenerate ? VISIBLE : GONE);
        delete.setVisibility(showDelete ? VISIBLE : GONE);

        int tps = AiFormat.tokensPerSecond(next.outputTokens(), next.elapsedMillis());
        String text = AiFormat.messageMeta(theme.context, next.elapsedMillis(), tps,
                next.outputTokens());
        meta.setText(text);
        meta.setVisibility(text.isEmpty() ? INVISIBLE : VISIBLE);
    }

    @NonNull
    private ImageView button(@DrawableRes int icon, @StringRes int description) {
        ImageView btn = theme.iconButton(icon, theme.text3, 40, 10,
                theme.context.getString(description));
        btn.setClickable(true);
        btn.setFocusable(true);
        AppMotion.attachPressFeedback(btn, AppTokens.PRESS_SCALE_BUTTON);
        return btn;
    }
}
