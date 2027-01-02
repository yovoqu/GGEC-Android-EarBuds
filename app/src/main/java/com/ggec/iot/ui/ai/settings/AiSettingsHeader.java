package com.ggec.iot.ui.ai.settings;

import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.ColorInt;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.appcompat.app.AppCompatActivity;

import com.ggec.iot.R;
import com.ggec.iot.ui.ai.AiTheme;
import com.ggec.iot.ui.design.AppHeaderButton;
import com.ggec.iot.ui.design.motion.AppMotion;
import com.ggec.iot.ui.design.motion.ScrollEdgeController;

/**
 * 设置类页面共用的页头：返回按键 + 页名 20sp + 滚动联动分隔发丝线。
 * <p>统一采用 {@link AppHeaderButton} 圆形微质感按键体系，自适应深浅色模式。</p>
 */
public final class AiSettingsHeader {

    private final LinearLayout root;
    private final TextView title;
    private final TextView status;
    private final View hairline;

    public AiSettingsHeader(@NonNull AppCompatActivity activity, @NonNull AiTheme theme, @StringRes int titleRes,
                     @NonNull Runnable onBack) {
        root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);

        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(theme.dp(AiTheme.HEADER_HEIGHT));
        row.setPadding(theme.dp(AiTheme.PAGE_INSET), theme.dp(AiTheme.SPACE_XS), theme.dp(AiTheme.PAGE_INSET), 0);

        AppHeaderButton back = new AppHeaderButton(activity, theme.base, AppHeaderButton.Style.NEUTRAL)
                .icon(R.drawable.ic_ai_back)
                .contentDesc(R.string.ai_settings_back)
                .onClick(view -> onBack.run());
        row.addView(back, back.createLinearLayoutParams());

        title = theme.text(AiTheme.TEXT_HEADLINE, theme.text1, AiTheme.Weight.MEDIUM);
        title.setText(titleRes);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        titleParams.setMarginStart(theme.dp(AiTheme.SPACE_M));
        row.addView(title, titleParams);

        status = theme.text(AiTheme.TEXT_CAPTION, theme.text3);
        status.setSingleLine(true);
        status.setEllipsize(TextUtils.TruncateAt.END);
        status.setGravity(Gravity.END);
        status.setVisibility(View.GONE);
        LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        statusParams.setMarginStart(theme.dp(AiTheme.SPACE_S));
        row.addView(status, statusParams);

        root.addView(row, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        hairline = ScrollEdgeController.createHairline(theme.base);
        root.addView(hairline);
    }

    @NonNull
    public View view() {
        return root;
    }

    @NonNull
    public View hairline() {
        return hairline;
    }

    public void setTitle(@NonNull CharSequence text) {
        if (!text.equals(title.getText())) {
            title.setText(text);
        }
    }

    /**
     * 页头右侧状态：传 null 或空串即清空。文本高度小于 56dp 行高，显隐不改变页头尺寸。
     */
    public void setStatus(@Nullable CharSequence text, @ColorInt int color) {
        boolean animate = root.isAttachedToWindow() && root.isLaidOut();
        if (text == null || text.length() == 0) {
            status.setText("");
            AppMotion.setVisibilityFade(status, false, animate);
            return;
        }
        status.setTextColor(color);
        status.setText(text);
        AppMotion.setVisibilityFade(status, true, animate);
    }
}
