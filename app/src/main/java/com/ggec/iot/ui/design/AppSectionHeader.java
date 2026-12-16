package com.ggec.iot.ui.design;

import android.content.Context;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.NonNull;

/**
 * Tier 3 — 统一区块标题组件（替代历史重复的 AiSectionHeader 与 VoiceSectionHeader）。
 */
public final class AppSectionHeader {

    private AppSectionHeader() {
    }

    @NonNull
    public static View titleOnly(@NonNull AppTheme theme, @NonNull Context context,
                                 @NonNull CharSequence title) {
        LinearLayout header = container(theme, context);
        TextView label = title(theme);
        label.setText(title);
        header.addView(label, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return header;
    }

    @NonNull
    public static View withAction(@NonNull AppTheme theme, @NonNull Context context,
                                  @NonNull TextView title,
                                  @NonNull TextView action,
                                  @NonNull Runnable onAction) {
        LinearLayout header = container(theme, context);
        header.addView(title, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        action.setOnClickListener(view -> onAction.run());
        header.addView(action, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return header;
    }

    @NonNull
    public static TextView action(@NonNull AppTheme theme) {
        TextView action = theme.text(AppTokens.TEXT_CAPTION, theme.brand, AppTheme.Weight.MEDIUM);
        action.setPadding(theme.dp(10f), theme.dp(5f), theme.dp(10f), theme.dp(5f));
        action.setBackground(theme.pressable(
                theme.rounded(theme.brandSoft, AppTokens.RADIUS_PILL), AppTokens.RADIUS_PILL));
        return action;
    }

    @NonNull
    public static TextView title(@NonNull AppTheme theme) {
        TextView label = theme.text(AppTokens.TEXT_CAPTION, theme.text3, AppTheme.Weight.MEDIUM);
        label.setLetterSpacing(0.02f);
        return label;
    }

    @NonNull
    private static LinearLayout container(@NonNull AppTheme theme, @NonNull Context context) {
        LinearLayout header = new LinearLayout(context);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(theme.dp(AppTokens.LIST_EDGE), theme.dp(AppTokens.SPACE_24),
                theme.dp(AppTokens.LIST_EDGE), theme.dp(AppTokens.SPACE_8));
        return header;
    }
}
