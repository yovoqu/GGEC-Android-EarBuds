package com.ggec.iot.ui.ai.settings;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.ggec.iot.R;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.design.AppHeaderButton;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.ScrollEdgeController;

/** 平台详情页页头：返回、标题、可选徽标与滚动联动发丝线。统一采用 {@link AppHeaderButton} 圆形微质感按键。 */
final class PlatformHeader {

    private final Context context;
    private final LinearLayout root;
    private final TextView title;
    private final TextView badge;
    private final View hairline;
    @Nullable
    private String signature;

    PlatformHeader(@NonNull Context context, @NonNull AiTheme theme, @NonNull Runnable onBack) {
        this.context = context;
        root = new LinearLayout(context);
        root.setOrientation(LinearLayout.VERTICAL);

        LinearLayout row = new LinearLayout(context);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(theme.dp(AiTheme.HEADER_HEIGHT));
        row.setPadding(theme.dp(AiTheme.PAGE_INSET), 0, theme.dp(AiTheme.PAGE_INSET), 0);

        AppHeaderButton back = new AppHeaderButton(context, theme.base, AppHeaderButton.Style.NEUTRAL)
                .icon(R.drawable.ic_ai_back)
                .contentDesc(R.string.ai_cancel)
                .onClick(view -> onBack.run());
        row.addView(back, back.createLinearLayoutParams());

        title = theme.text(AiTheme.TEXT_HEADLINE, theme.text1, AiTheme.Weight.MEDIUM);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleParams.setMarginStart(theme.dp(AiTheme.SPACE_M));
        row.addView(title, titleParams);

        badge = theme.text(AiTheme.TEXT_CAPTION, theme.text3);
        badge.setPadding(theme.dp(AiTheme.SPACE_S), 0, theme.dp(AiTheme.SPACE_S), 0);
        badge.setBackground(theme.rounded(theme.fill, AiTheme.RADIUS_ROW));
        badge.setVisibility(View.GONE);
        row.addView(badge, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        hairline = ScrollEdgeController.createHairline(theme.base);
        root.addView(hairline);
    }

    @NonNull
    View view() {
        return root;
    }

    @NonNull
    View hairline() {
        return hairline;
    }

    void bind(@NonNull String nextTitle, @Nullable AiText nextBadge) {
        String resolved = nextBadge == null ? null : nextBadge.resolve(context);
        String nextSignature = nextTitle + "\u0000" + resolved;
        if (nextSignature.equals(signature)) {
            return;
        }
        boolean animate = signature != null && root.isAttachedToWindow() && root.isLaidOut();
        signature = nextSignature;
        title.setText(nextTitle);
        if (resolved != null) {
            badge.setText(resolved);
        }
        AppMotion.setVisibilityScaleFade(badge, resolved != null, animate);
    }
}
