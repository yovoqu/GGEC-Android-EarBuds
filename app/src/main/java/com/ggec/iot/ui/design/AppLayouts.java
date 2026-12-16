package com.ggec.iot.ui.design;

import android.view.ViewGroup;
import android.widget.LinearLayout;

import androidx.annotation.NonNull;

/**
 * Tier 3 — 统一 LinearLayout 布局参数工厂，消除各页面私自重复定义 matchWrap / wrapWrap。
 */
public final class AppLayouts {

    private AppLayouts() {
    }

    @NonNull
    public static LinearLayout.LayoutParams matchWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    @NonNull
    public static LinearLayout.LayoutParams wrapWrap() {
        return new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    @NonNull
    public static LinearLayout.LayoutParams listInset(@NonNull AppTheme theme, float topDp, float bottomDp) {
        LinearLayout.LayoutParams params = matchWrap();
        params.leftMargin = theme.dp(AppTokens.LIST_EDGE);
        params.rightMargin = theme.dp(AppTokens.LIST_EDGE);
        params.topMargin = theme.dp(topDp);
        params.bottomMargin = theme.dp(bottomDp);
        return params;
    }
}
